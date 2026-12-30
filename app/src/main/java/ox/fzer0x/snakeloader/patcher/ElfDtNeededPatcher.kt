package ox.fzer0x.snakeloader.patcher

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Pure-Kotlin ELF64 & ELF32 `DT_NEEDED` injector for embedding `libfrida-gadget.so` (or any custom
 * shared library) directly into a target Android `.so` without requiring external `patchelf` or `LIEF`.
 *
 * Uses a two-tier strategy:
 * - **Strategy A (In-Place Zero-Relocation)**: Writes the library name into trailing null padding
 *   after `.dynstr` (within the same `PT_LOAD` segment) and inserts `DT_NEEDED` into an existing
 *   spare `DT_NULL` slot in `PT_DYNAMIC`. Zero section/address relocation.
 * - **Strategy B (Universal Segment Append)**: When no in-place padding exists, extends the final
 *   `PT_LOAD` segment at EOF with a relocated copy of `.dynstr` (plus the new library name) and a
 *   relocated `PT_DYNAMIC` table containing the new `DT_NEEDED` entry and updated `DT_STRTAB`/`DT_STRSZ`.
 */
object ElfDtNeededPatcher {

    private const val PT_LOAD = 1
    private const val PT_DYNAMIC = 2
    private const val PF_R = 4

    private const val DT_NULL = 0L
    private const val DT_NEEDED = 1L
    private const val DT_STRTAB = 5L
    private const val DT_STRSZ = 10L
    private const val DT_SONAME = 14L

    private const val SHT_NULL = 0
    private const val SHT_STRTAB = 3
    private const val SHT_DYNAMIC = 6
    private const val SHT_NOBITS = 8
    private const val SHF_ALLOC = 0x2L
    private const val SHN_LORESERVE = 0xFF00

    enum class PatchStrategy {
        ALREADY_PRESENT,
        IN_PLACE,
        SEGMENT_APPEND
    }

    data class PatchResult(
        val patchedBytes: ByteArray,
        val strategy: PatchStrategy,
        val is64Bit: Boolean,
        val existingNeededCount: Int
    )

    private data class Phdr(
        val index: Int,
        val headerOffset: Int,
        val type: Int,
        val flags: Int,
        val fileOffset: Long,
        val vaddr: Long,
        val paddr: Long,
        val fileSize: Long,
        val memSize: Long,
        val align: Long
    )

    private data class Shdr(
        val name: Int,
        val type: Int,
        val flags: Long,
        val addr: Long,
        val offset: Long,
        val size: Long,
        val link: Int,
        val info: Int,
        val addrAlign: Long,
        val entSize: Long
    )

    private data class SectionTableInfo(
        val shoff: Long,
        val shentsize: Int,
        val shnum: Int,
        val shstrndx: Int,
        val sections: List<Shdr>
    )

    /**
     * Reads all current `DT_NEEDED` shared library names from an ELF64 or ELF32 `.so` byte array.
     */
    fun readNeededLibraries(elfBytes: ByteArray): List<String> {
        if (elfBytes.size < 64) return emptyList()
        if (elfBytes[0] != 0x7F.toByte() || elfBytes[1] != 'E'.code.toByte() ||
            elfBytes[2] != 'L'.code.toByte() || elfBytes[3] != 'F'.code.toByte()
        ) return emptyList()

        val is64 = elfBytes[4].toInt() == 2
        val isLittle = elfBytes[5].toInt() == 1
        val bb = ByteBuffer.wrap(elfBytes).order(if (isLittle) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN)

        val phdrs = parseProgramHeaders(bb, is64)
        val dynPhdr = phdrs.firstOrNull { it.type == PT_DYNAMIC } ?: return emptyList()
        val loads = phdrs.filter { it.type == PT_LOAD }

        val entrySize = if (is64) 16 else 8
        val maxEntries = (dynPhdr.fileSize / entrySize).toInt()
        val dynBase = dynPhdr.fileOffset.toInt()
        if (dynBase < 0 || dynBase + dynPhdr.fileSize > elfBytes.size) return emptyList()

        var strtabVaddr = -1L
        var strsz = -1L
        val neededOffsets = mutableListOf<Long>()

        for (i in 0 until maxEntries) {
            val pos = dynBase + i * entrySize
            val tag = if (is64) bb.getLong(pos) else bb.getInt(pos).toLong()
            val value = if (is64) bb.getLong(pos + 8) else (bb.getInt(pos + 4).toLong() and 0xFFFFFFFFL)
            if (tag == DT_NULL) break
            when (tag) {
                DT_STRTAB -> strtabVaddr = value
                DT_STRSZ -> strsz = value
                DT_NEEDED -> neededOffsets.add(value)
            }
        }
        if (strtabVaddr < 0L || strsz <= 0L) return emptyList()

        val strtabFileOff = vaddrToFileOffset(loads, strtabVaddr)?.toInt() ?: return emptyList()
        return neededOffsets.mapNotNull { off ->
            readCString(elfBytes, strtabFileOff + off.toInt())
        }
    }

    /**
     * Injects [libName] (e.g. `"libfrida-gadget.so"`) as a `DT_NEEDED` dependency into [elfBytes].
     * When [prepend] is `true`, inserts the new `DT_NEEDED` entry at index 0 of `PT_DYNAMIC` so the
     * Android linker loads it before all other native dependencies.
     */
    fun injectNeededLibrary(
        elfBytes: ByteArray,
        libName: String,
        prepend: Boolean = false
    ): PatchResult {
        require(libName.isNotBlank() && !libName.contains('\u0000')) { "Invalid library name: '$libName'" }
        require(elfBytes.size >= 64) { "Input is too small to be a valid ELF binary" }
        require(
            elfBytes[0] == 0x7F.toByte() && elfBytes[1] == 'E'.code.toByte() &&
                elfBytes[2] == 'L'.code.toByte() && elfBytes[3] == 'F'.code.toByte()
        ) { "Input is not a valid ELF binary" }

        val is64 = elfBytes[4].toInt() == 2
        val is32 = elfBytes[4].toInt() == 1
        require(is64 || is32) { "Unsupported ELF class: ${elfBytes[4]}" }

        val isLittle = elfBytes[5].toInt() == 1
        val order = if (isLittle) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN
        val existingNeeded = readNeededLibraries(elfBytes)
        if (existingNeeded.any { it == libName }) {
            val repaired = ensureValidSectionHeaders(elfBytes.copyOf(), is64, order)
            return PatchResult(
                patchedBytes = repaired,
                strategy = PatchStrategy.ALREADY_PRESENT,
                is64Bit = is64,
                existingNeededCount = existingNeeded.size
            )
        }

        val bb = ByteBuffer.wrap(elfBytes).order(order)
        val phdrs = parseProgramHeaders(bb, is64)
        val dynPhdr = phdrs.firstOrNull { it.type == PT_DYNAMIC }
            ?: throw IllegalStateException("ELF binary has no PT_DYNAMIC segment")
        val loads = phdrs.filter { it.type == PT_LOAD }
        require(loads.isNotEmpty()) { "ELF binary has no PT_LOAD segments" }

        val entrySize = if (is64) 16 else 8
        val maxDynEntries = (dynPhdr.fileSize / entrySize).toInt()
        val dynFileOff = dynPhdr.fileOffset.toInt()
        require(dynFileOff >= 0 && dynFileOff + dynPhdr.fileSize <= elfBytes.size) {
            "PT_DYNAMIC lies outside file bounds"
        }

        var strtabVaddr = -1L
        var strsz = -1L
        var strszEntryIdx = -1
        var firstNullIdx = -1
        val dynEntries = mutableListOf<Pair<Long, Long>>()

        for (i in 0 until maxDynEntries) {
            val pos = dynFileOff + i * entrySize
            val tag = if (is64) bb.getLong(pos) else bb.getInt(pos).toLong()
            val value = if (is64) bb.getLong(pos + 8) else (bb.getInt(pos + 4).toLong() and 0xFFFFFFFFL)
            if (tag == DT_NULL) {
                firstNullIdx = i
                break
            }
            dynEntries.add(tag to value)
            when (tag) {
                DT_STRTAB -> strtabVaddr = value
                DT_STRSZ -> {
                    strsz = value
                    strszEntryIdx = i
                }
            }
        }
        require(strtabVaddr >= 0L && strsz > 0L) { "ELF PT_DYNAMIC is missing DT_STRTAB or DT_STRSZ" }

        val strtabLoad = loads.firstOrNull { strtabVaddr >= it.vaddr && strtabVaddr < it.vaddr + it.fileSize }
            ?: throw IllegalStateException("DT_STRTAB vaddr 0x${java.lang.Long.toHexString(strtabVaddr)} not mapped in PT_LOAD")
        val strtabFileOff = (strtabLoad.fileOffset + (strtabVaddr - strtabLoad.vaddr)).toInt()
        val strtabEndFileOff = strtabFileOff + strsz.toInt()
        val nameBytes = (libName + "\u0000").toByteArray(Charsets.US_ASCII)

        // Check Strategy A: In-Place Zero-Relocation
        val hasSpareDynSlot = firstNullIdx >= 0 && (firstNullIdx + 1) < maxDynEntries
        val segEndFileOff = (strtabLoad.fileOffset + strtabLoad.fileSize).toInt()
        val hasInPlaceStrPadding = hasSpareDynSlot &&
            strtabEndFileOff + nameBytes.size <= minOf(segEndFileOff, elfBytes.size) &&
            (strtabEndFileOff until strtabEndFileOff + nameBytes.size).all { elfBytes[it] == 0.toByte() }

        if (hasInPlaceStrPadding) {
            val out = elfBytes.copyOf()
            val outBb = ByteBuffer.wrap(out).order(order)
            val newStrOffset = strsz
            val updatedStrsz = strsz + nameBytes.size

            // 1. Write library name into trailing null padding of .dynstr
            System.arraycopy(nameBytes, 0, out, strtabEndFileOff, nameBytes.size)

            if (prepend) {
                // Shift existing dynamic entries [0 until firstNullIdx] right by 1 slot and insert DT_NEEDED at slot 0
                for (i in (firstNullIdx - 1) downTo 0) {
                    val (t, v) = dynEntries[i]
                    val adjustedVal = if (t == DT_STRSZ) updatedStrsz else v
                    writeDynEntry(outBb, dynFileOff + (i + 1) * entrySize, is64, t, adjustedVal)
                }
                writeDynEntry(outBb, dynFileOff, is64, DT_NEEDED, newStrOffset)
                writeDynEntry(outBb, dynFileOff + (firstNullIdx + 1) * entrySize, is64, DT_NULL, 0L)
            } else {
                // 2. Update DT_STRSZ
                if (strszEntryIdx >= 0) {
                    writeDynEntry(outBb, dynFileOff + strszEntryIdx * entrySize, is64, DT_STRSZ, updatedStrsz)
                }

                // 3. Insert DT_NEEDED at firstNullIdx and DT_NULL right after it
                writeDynEntry(outBb, dynFileOff + firstNullIdx * entrySize, is64, DT_NEEDED, newStrOffset)
                writeDynEntry(outBb, dynFileOff + (firstNullIdx + 1) * entrySize, is64, DT_NULL, 0L)
            }

            // 4. Keep .dynstr section header size consistent if present, and repair stripped section headers
            updateInPlaceDynstrSectionSize(outBb, is64, strtabVaddr, updatedStrsz)
            val finalBytes = ensureValidSectionHeaders(out, is64, order)

            return PatchResult(
                patchedBytes = finalBytes,
                strategy = PatchStrategy.IN_PLACE,
                is64Bit = is64,
                existingNeededCount = existingNeeded.size
            )
        }

        // Strategy B: Universal Segment Append (relocate .dynstr + PT_DYNAMIC into extended final PT_LOAD)
        val lastLoad = loads.maxByOrNull { it.vaddr + it.memSize }
            ?: throw IllegalStateException("No PT_LOAD found for segment append")

        val origSectionTable = parseValidSectionTable(elfBytes, is64, order)
        val origLoadFileEnd = lastLoad.fileOffset + lastLoad.fileSize
        val otherLoadMaxEnd = loads.filter { it.index != lastLoad.index }
            .maxOfOrNull { it.fileOffset + it.fileSize } ?: 0L
        // Only copy loaded bytes; trailing non-loaded data (e.g. old .shstrtab / section headers) must
        // NOT leak into lastLoad's .bss range when p_filesz is extended past p_memsz.
        val copyEnd = maxOf(origLoadFileEnd, otherLoadMaxEnd).coerceAtMost(elfBytes.size.toLong())

        // Ensure appended region starts past BOTH loaded file data AND lastLoad's BSS (memSize > fileSize)
        val lastLoadMemEnd = lastLoad.vaddr + lastLoad.memSize
        val requiredFileSizeForBss = lastLoad.fileOffset + lastLoad.memSize
        val baseAppendFileOff = alignUp(maxOf(copyEnd, requiredFileSizeForBss), 16L)
        val newDynstrFileOff = baseAppendFileOff
        val newDynstrVaddr = lastLoad.vaddr + (newDynstrFileOff - lastLoad.fileOffset)

        val newDynstrBytes = ByteArray(strsz.toInt() + nameBytes.size)
        System.arraycopy(elfBytes, strtabFileOff, newDynstrBytes, 0, strsz.toInt())
        System.arraycopy(nameBytes, 0, newDynstrBytes, strsz.toInt(), nameBytes.size)
        val newStrOffset = strsz

        val newDynFileOff = alignUp(newDynstrFileOff + newDynstrBytes.size.toLong(), 16L)
        val newDynVaddr = lastLoad.vaddr + (newDynFileOff - lastLoad.fileOffset)

        // Build new dynamic entries list: prepend or append DT_NEEDED, update DT_STRTAB & DT_STRSZ, end with DT_NULL
        val newDynEntries = ArrayList<Pair<Long, Long>>(dynEntries.size + 2)
        if (prepend) {
            newDynEntries.add(DT_NEEDED to newStrOffset)
        }
        for ((tag, value) in dynEntries) {
            when (tag) {
                DT_STRTAB -> newDynEntries.add(DT_STRTAB to newDynstrVaddr)
                DT_STRSZ -> newDynEntries.add(DT_STRSZ to newDynstrBytes.size.toLong())
                else -> newDynEntries.add(tag to value)
            }
        }
        if (!prepend) {
            newDynEntries.add(DT_NEEDED to newStrOffset)
        }
        newDynEntries.add(DT_NULL to 0L)

        val newDynByteSize = newDynEntries.size.toLong() * entrySize
        val extendedLoadEnd = alignUp(newDynFileOff + newDynByteSize, 16L)

        // Plan relocated section headers & any trailing non-SHF_ALLOC sections (such as .shstrtab)
        // placed strictly AFTER extendedLoadEnd (outside PT_LOAD) so Android Bionic's
        // ReadSectionHeaders() / e_shstrndx validation passes on Android 10–16+.
        val shdrSize = if (is64) 64 else 40
        var trailerCursor = extendedLoadEnd
        val trailingCopies = mutableListOf<Triple<Long, Long, Int>>() // (srcOff, dstOff, len)
        val updatedSections: List<Shdr>?
        val finalShoff: Long
        val finalShnum: Int
        val finalShstrndx: Int

        if (origSectionTable != null) {
            val rebuilt = ArrayList<Shdr>(origSectionTable.sections.size)
            for (sh in origSectionTable.sections) {
                when {
                    sh.type == SHT_DYNAMIC -> {
                        rebuilt.add(
                            sh.copy(
                                addr = newDynVaddr,
                                offset = newDynFileOff,
                                size = newDynByteSize
                            )
                        )
                    }
                    sh.type == SHT_STRTAB && sh.addr == strtabVaddr && sh.addr != 0L -> {
                        rebuilt.add(
                            sh.copy(
                                addr = newDynstrVaddr,
                                offset = newDynstrFileOff,
                                size = newDynstrBytes.size.toLong()
                            )
                        )
                    }
                    sh.type != SHT_NULL &&
                        sh.type != SHT_NOBITS &&
                        (sh.flags and SHF_ALLOC) == 0L &&
                        sh.size > 0L &&
                        sh.offset >= 0L &&
                        sh.offset + sh.size <= elfBytes.size.toLong() &&
                        sh.offset + sh.size > copyEnd -> {
                        val align = sh.addrAlign.coerceIn(1L, 16L)
                        val dstOff = alignUp(trailerCursor, align)
                        trailingCopies.add(Triple(sh.offset, dstOff, sh.size.toInt()))
                        trailerCursor = dstOff + sh.size
                        rebuilt.add(sh.copy(offset = dstOff))
                    }
                    else -> rebuilt.add(sh)
                }
            }
            updatedSections = rebuilt
            finalShoff = alignUp(trailerCursor, 8L)
            finalShnum = origSectionTable.shnum
            finalShstrndx = origSectionTable.shstrndx
            trailerCursor = finalShoff + finalShnum.toLong() * shdrSize
        } else {
            updatedSections = null
            finalShoff = 0L
            finalShnum = 0
            finalShstrndx = 0
        }

        val outBaseSize = trailerCursor.toInt()
        val out = ByteArray(outBaseSize)
        // Copy only loaded prefix; [copyEnd, baseAppendFileOff) stays 0x00 so .bss is cleanly zeroed
        System.arraycopy(elfBytes, 0, out, 0, copyEnd.toInt())

        // Copy relocated .dynstr
        System.arraycopy(newDynstrBytes, 0, out, newDynstrFileOff.toInt(), newDynstrBytes.size)

        // Write relocated .dynamic
        val outBb = ByteBuffer.wrap(out).order(order)
        for ((idx, pair) in newDynEntries.withIndex()) {
            writeDynEntry(outBb, newDynFileOff.toInt() + idx * entrySize, is64, pair.first, pair.second)
        }

        // Extend final PT_LOAD segment to cover appended .dynstr + .dynamic (excluding trailing section headers)
        val extendedLoadSize = extendedLoadEnd - lastLoad.fileOffset
        val extendedFlags = lastLoad.flags or PF_R
        writePhdr(
            outBb,
            is64 = is64,
            headerOffset = lastLoad.headerOffset,
            type = lastLoad.type,
            flags = extendedFlags,
            fileOffset = lastLoad.fileOffset,
            vaddr = lastLoad.vaddr,
            paddr = lastLoad.paddr,
            fileSize = extendedLoadSize,
            memSize = maxOf(extendedLoadSize, lastLoadMemEnd - lastLoad.vaddr),
            align = lastLoad.align
        )

        // Repoint PT_DYNAMIC to the new relocated .dynamic table
        writePhdr(
            outBb,
            is64 = is64,
            headerOffset = dynPhdr.headerOffset,
            type = dynPhdr.type,
            flags = dynPhdr.flags or PF_R,
            fileOffset = newDynFileOff,
            vaddr = newDynVaddr,
            paddr = newDynVaddr,
            fileSize = newDynByteSize,
            memSize = newDynByteSize,
            align = dynPhdr.align
        )

        val finalBytes = if (updatedSections != null) {
            for ((srcOff, dstOff, len) in trailingCopies) {
                System.arraycopy(elfBytes, srcOff.toInt(), out, dstOff.toInt(), len)
            }
            for ((idx, sh) in updatedSections.withIndex()) {
                writeShdr(outBb, is64, finalShoff.toInt() + idx * shdrSize, sh)
            }
            writeElfSectionHeaderFields(outBb, is64, finalShoff, shdrSize, finalShnum, finalShstrndx)
            out
        } else {
            // Original ELF had stripped/missing section headers — synthesize minimal SHT_NULL + .shstrtab
            appendMinimalSectionHeaders(out, is64, order)
        }

        return PatchResult(
            patchedBytes = finalBytes,
            strategy = PatchStrategy.SEGMENT_APPEND,
            is64Bit = is64,
            existingNeededCount = existingNeeded.size
        )
    }

    /**
     * Verifies that [elfBytes] has a Bionic-compatible section header table (`e_shnum >= 2`,
     * `e_shstrndx in 1 until e_shnum`, valid bounds, and a valid `SHT_STRTAB` `.shstrtab`).
     */
    fun hasValidSectionHeaders(elfBytes: ByteArray): Boolean {
        if (elfBytes.size < 64) return false
        if (elfBytes[0] != 0x7F.toByte() || elfBytes[1] != 'E'.code.toByte() ||
            elfBytes[2] != 'L'.code.toByte() || elfBytes[3] != 'F'.code.toByte()
        ) return false
        val is64 = elfBytes[4].toInt() == 2
        val is32 = elfBytes[4].toInt() == 1
        if (!is64 && !is32) return false
        val order = if (elfBytes[5].toInt() == 1) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN
        return parseValidSectionTable(elfBytes, is64, order) != null
    }

    private fun ensureValidSectionHeaders(elfBytes: ByteArray, is64: Boolean, order: ByteOrder): ByteArray {
        return if (parseValidSectionTable(elfBytes, is64, order) != null) {
            elfBytes
        } else {
            appendMinimalSectionHeaders(elfBytes, is64, order)
        }
    }

    private fun parseValidSectionTable(elfBytes: ByteArray, is64: Boolean, order: ByteOrder): SectionTableInfo? {
        val minHeader = if (is64) 64 else 52
        if (elfBytes.size < minHeader) return null
        val bb = ByteBuffer.wrap(elfBytes).order(order)
        val expectedShdrSize = if (is64) 64 else 40
        val shoff = if (is64) bb.getLong(40) else (bb.getInt(32).toLong() and 0xFFFFFFFFL)
        val shentsize = (if (is64) bb.getShort(58) else bb.getShort(46)).toInt() and 0xFFFF
        val shnum = (if (is64) bb.getShort(60) else bb.getShort(48)).toInt() and 0xFFFF
        val shstrndx = (if (is64) bb.getShort(62) else bb.getShort(50)).toInt() and 0xFFFF

        if (shoff <= 0L || shentsize != expectedShdrSize) return null
        if (shnum < 2 || shnum >= SHN_LORESERVE) return null
        if (shstrndx <= 0 || shstrndx >= shnum) return null
        val tableEnd = shoff + shnum.toLong() * shentsize.toLong()
        if (tableEnd < shoff || tableEnd > elfBytes.size.toLong()) return null

        val sections = ArrayList<Shdr>(shnum)
        for (i in 0 until shnum) {
            val pos = (shoff + i.toLong() * shentsize.toLong()).toInt()
            sections.add(readShdr(bb, is64, pos))
        }

        val shstrtab = sections[shstrndx]
        if (shstrtab.type != SHT_STRTAB || shstrtab.size <= 0L) return null
        if (shstrtab.offset < 0L || shstrtab.offset + shstrtab.size > elfBytes.size.toLong()) return null

        return SectionTableInfo(shoff, shentsize, shnum, shstrndx, sections)
    }

    private fun updateInPlaceDynstrSectionSize(
        bb: ByteBuffer,
        is64: Boolean,
        strtabVaddr: Long,
        updatedStrsz: Long
    ) {
        val expectedShdrSize = if (is64) 64 else 40
        val shoff = if (is64) bb.getLong(40) else (bb.getInt(32).toLong() and 0xFFFFFFFFL)
        val shentsize = (if (is64) bb.getShort(58) else bb.getShort(46)).toInt() and 0xFFFF
        val shnum = (if (is64) bb.getShort(60) else bb.getShort(48)).toInt() and 0xFFFF
        if (shoff <= 0L || shentsize != expectedShdrSize || shnum < 2 || shnum >= SHN_LORESERVE) return
        if (shoff + shnum.toLong() * shentsize.toLong() > bb.capacity().toLong()) return

        for (i in 0 until shnum) {
            val pos = (shoff + i.toLong() * shentsize.toLong()).toInt()
            val sh = readShdr(bb, is64, pos)
            if (sh.type == SHT_STRTAB && sh.addr == strtabVaddr && sh.addr != 0L) {
                writeShdr(bb, is64, pos, sh.copy(size = updatedStrsz))
                break
            }
        }
    }

    /**
     * Appends a minimal valid 2-entry Section Header Table (`SHT_NULL` + `.shstrtab`) at EOF
     * so Android Bionic (`e_shnum >= 2`, `e_shstrndx = 1`) loads the library without failing
     * `has invalid e_shstrndx`.
     */
    private fun appendMinimalSectionHeaders(elfBytes: ByteArray, is64: Boolean, order: ByteOrder): ByteArray {
        val shdrSize = if (is64) 64 else 40
        val shstrtabBytes = "\u0000.shstrtab\u0000".toByteArray(Charsets.US_ASCII)
        val shstrtabOff = alignUp(elfBytes.size.toLong(), 8L)
        val shdrTableOff = alignUp(shstrtabOff + shstrtabBytes.size.toLong(), 8L)
        val totalSize = (shdrTableOff + 2L * shdrSize).toInt()

        val out = ByteArray(totalSize)
        System.arraycopy(elfBytes, 0, out, 0, elfBytes.size)
        System.arraycopy(shstrtabBytes, 0, out, shstrtabOff.toInt(), shstrtabBytes.size)

        val outBb = ByteBuffer.wrap(out).order(order)
        // Section 0: SHT_NULL (already zeroed)
        // Section 1: .shstrtab
        writeShdr(
            outBb,
            is64 = is64,
            offset = shdrTableOff.toInt() + shdrSize,
            sh = Shdr(
                name = 1, // ".shstrtab"
                type = SHT_STRTAB,
                flags = 0L,
                addr = 0L,
                offset = shstrtabOff,
                size = shstrtabBytes.size.toLong(),
                link = 0,
                info = 0,
                addrAlign = 1L,
                entSize = 0L
            )
        )
        writeElfSectionHeaderFields(outBb, is64, shdrTableOff, shdrSize, shnum = 2, shstrndx = 1)
        return out
    }

    private fun readShdr(bb: ByteBuffer, is64: Boolean, pos: Int): Shdr {
        return if (is64) {
            Shdr(
                name = bb.getInt(pos),
                type = bb.getInt(pos + 4),
                flags = bb.getLong(pos + 8),
                addr = bb.getLong(pos + 16),
                offset = bb.getLong(pos + 24),
                size = bb.getLong(pos + 32),
                link = bb.getInt(pos + 40),
                info = bb.getInt(pos + 44),
                addrAlign = bb.getLong(pos + 48),
                entSize = bb.getLong(pos + 56)
            )
        } else {
            Shdr(
                name = bb.getInt(pos),
                type = bb.getInt(pos + 4),
                flags = bb.getInt(pos + 8).toLong() and 0xFFFFFFFFL,
                addr = bb.getInt(pos + 12).toLong() and 0xFFFFFFFFL,
                offset = bb.getInt(pos + 16).toLong() and 0xFFFFFFFFL,
                size = bb.getInt(pos + 20).toLong() and 0xFFFFFFFFL,
                link = bb.getInt(pos + 24),
                info = bb.getInt(pos + 28),
                addrAlign = bb.getInt(pos + 32).toLong() and 0xFFFFFFFFL,
                entSize = bb.getInt(pos + 36).toLong() and 0xFFFFFFFFL
            )
        }
    }

    private fun writeShdr(bb: ByteBuffer, is64: Boolean, offset: Int, sh: Shdr) {
        if (is64) {
            bb.putInt(offset, sh.name)
            bb.putInt(offset + 4, sh.type)
            bb.putLong(offset + 8, sh.flags)
            bb.putLong(offset + 16, sh.addr)
            bb.putLong(offset + 24, sh.offset)
            bb.putLong(offset + 32, sh.size)
            bb.putInt(offset + 40, sh.link)
            bb.putInt(offset + 44, sh.info)
            bb.putLong(offset + 48, sh.addrAlign)
            bb.putLong(offset + 56, sh.entSize)
        } else {
            bb.putInt(offset, sh.name)
            bb.putInt(offset + 4, sh.type)
            bb.putInt(offset + 8, sh.flags.toInt())
            bb.putInt(offset + 12, sh.addr.toInt())
            bb.putInt(offset + 16, sh.offset.toInt())
            bb.putInt(offset + 20, sh.size.toInt())
            bb.putInt(offset + 24, sh.link)
            bb.putInt(offset + 28, sh.info)
            bb.putInt(offset + 32, sh.addrAlign.toInt())
            bb.putInt(offset + 36, sh.entSize.toInt())
        }
    }

    private fun writeElfSectionHeaderFields(
        bb: ByteBuffer,
        is64: Boolean,
        shoff: Long,
        shentsize: Int,
        shnum: Int,
        shstrndx: Int
    ) {
        if (is64) {
            bb.putLong(40, shoff)
            bb.putShort(58, shentsize.toShort())
            bb.putShort(60, shnum.toShort())
            bb.putShort(62, shstrndx.toShort())
        } else {
            bb.putInt(32, shoff.toInt())
            bb.putShort(46, shentsize.toShort())
            bb.putShort(48, shnum.toShort())
            bb.putShort(50, shstrndx.toShort())
        }
    }

    private fun parseProgramHeaders(bb: ByteBuffer, is64: Boolean): List<Phdr> {
        val phoff = if (is64) bb.getLong(32).toInt() else bb.getInt(28)
        val phentsize = if (is64) bb.getShort(54).toInt() and 0xFFFF else bb.getShort(42).toInt() and 0xFFFF
        val phnum = if (is64) bb.getShort(56).toInt() and 0xFFFF else bb.getShort(44).toInt() and 0xFFFF
        if (phoff <= 0 || phentsize < (if (is64) 56 else 32) || phnum <= 0) return emptyList()

        val list = ArrayList<Phdr>(phnum)
        for (i in 0 until phnum) {
            val off = phoff + i * phentsize
            if (off + phentsize > bb.capacity()) break
            if (is64) {
                list.add(
                    Phdr(
                        index = i,
                        headerOffset = off,
                        type = bb.getInt(off),
                        flags = bb.getInt(off + 4),
                        fileOffset = bb.getLong(off + 8),
                        vaddr = bb.getLong(off + 16),
                        paddr = bb.getLong(off + 24),
                        fileSize = bb.getLong(off + 32),
                        memSize = bb.getLong(off + 40),
                        align = bb.getLong(off + 48)
                    )
                )
            } else {
                list.add(
                    Phdr(
                        index = i,
                        headerOffset = off,
                        type = bb.getInt(off),
                        fileOffset = bb.getInt(off + 4).toLong() and 0xFFFFFFFFL,
                        vaddr = bb.getInt(off + 8).toLong() and 0xFFFFFFFFL,
                        paddr = bb.getInt(off + 12).toLong() and 0xFFFFFFFFL,
                        fileSize = bb.getInt(off + 16).toLong() and 0xFFFFFFFFL,
                        memSize = bb.getInt(off + 20).toLong() and 0xFFFFFFFFL,
                        flags = bb.getInt(off + 24),
                        align = bb.getInt(off + 28).toLong() and 0xFFFFFFFFL
                    )
                )
            }
        }
        return list
    }

    private fun writePhdr(
        bb: ByteBuffer,
        is64: Boolean,
        headerOffset: Int,
        type: Int,
        flags: Int,
        fileOffset: Long,
        vaddr: Long,
        paddr: Long,
        fileSize: Long,
        memSize: Long,
        align: Long
    ) {
        if (is64) {
            bb.putInt(headerOffset, type)
            bb.putInt(headerOffset + 4, flags)
            bb.putLong(headerOffset + 8, fileOffset)
            bb.putLong(headerOffset + 16, vaddr)
            bb.putLong(headerOffset + 24, paddr)
            bb.putLong(headerOffset + 32, fileSize)
            bb.putLong(headerOffset + 40, memSize)
            bb.putLong(headerOffset + 48, align)
        } else {
            bb.putInt(headerOffset, type)
            bb.putInt(headerOffset + 4, fileOffset.toInt())
            bb.putInt(headerOffset + 8, vaddr.toInt())
            bb.putInt(headerOffset + 12, paddr.toInt())
            bb.putInt(headerOffset + 16, fileSize.toInt())
            bb.putInt(headerOffset + 20, memSize.toInt())
            bb.putInt(headerOffset + 24, flags)
            bb.putInt(headerOffset + 28, align.toInt())
        }
    }

    private fun writeDynEntry(bb: ByteBuffer, offset: Int, is64: Boolean, tag: Long, value: Long) {
        if (is64) {
            bb.putLong(offset, tag)
            bb.putLong(offset + 8, value)
        } else {
            bb.putInt(offset, tag.toInt())
            bb.putInt(offset + 4, value.toInt())
        }
    }

    private fun vaddrToFileOffset(loads: List<Phdr>, vaddr: Long): Long? {
        val seg = loads.firstOrNull { vaddr >= it.vaddr && vaddr < it.vaddr + it.fileSize } ?: return null
        return seg.fileOffset + (vaddr - seg.vaddr)
    }

    private fun readCString(bytes: ByteArray, start: Int): String? {
        if (start < 0 || start >= bytes.size) return null
        var end = start
        while (end < bytes.size && bytes[end] != 0.toByte()) end++
        return if (end > start) String(bytes, start, end - start, Charsets.US_ASCII) else null
    }

    /**
     * Reads `DT_SONAME` from an ELF64/ELF32 file on disk using O(1) RAM via [RandomAccessFile].
     */
    fun readSoname(elfFile: File): String? = findSonameFileSpan(elfFile)?.second

    /**
     * Copies [inputElf] to [outputElf] and patches `DT_SONAME` in-place (zero relocation, O(1) RAM)
     * when [newSoname] fits within the existing `DT_SONAME` string slot.
     *
     * @return `true` if `DT_SONAME` was updated, `false` if no `DT_SONAME` exists, it already matched,
     * or [newSoname] was longer than the existing `DT_SONAME` slot.
     */
    fun patchSonameFileInPlace(inputElf: File, outputElf: File, newSoname: String): Boolean {
        if (newSoname.isBlank() || newSoname.contains('\u0000')) return false
        val span = findSonameFileSpan(inputElf) ?: return false
        val (fileOffset, existingName) = span
        if (existingName == newSoname) return false

        val newBytes = newSoname.toByteArray(Charsets.US_ASCII)
        val existingBytes = existingName.toByteArray(Charsets.US_ASCII)
        if (newBytes.size > existingBytes.size) return false

        inputElf.copyTo(outputElf, overwrite = true)
        RandomAccessFile(outputElf, "rw").use { raf ->
            raf.seek(fileOffset)
            raf.write(newBytes)
            // Zero-pad any leftover bytes from the previous longer SONAME
            val padLen = existingBytes.size - newBytes.size
            if (padLen > 0) {
                raf.write(ByteArray(padLen))
            }
        }
        return true
    }

    private fun findSonameFileSpan(elfFile: File): Pair<Long, String>? {
        if (!elfFile.exists() || !elfFile.isFile || elfFile.length() < 64L) return null
        return runCatching {
            RandomAccessFile(elfFile, "r").use { raf ->
                val ehdr = ByteArray(64)
                raf.readFully(ehdr)
                if (ehdr[0] != 0x7F.toByte() || ehdr[1] != 'E'.code.toByte() ||
                    ehdr[2] != 'L'.code.toByte() || ehdr[3] != 'F'.code.toByte()
                ) return@use null

                val is64 = ehdr[4].toInt() == 2
                val isLittle = ehdr[5].toInt() == 1
                val order = if (isLittle) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN
                val ebb = ByteBuffer.wrap(ehdr).order(order)

                val phoff = if (is64) ebb.getLong(32) else (ebb.getInt(28).toLong() and 0xFFFFFFFFL)
                val phentsize = (if (is64) ebb.getShort(54) else ebb.getShort(42)).toInt() and 0xFFFF
                val phnum = (if (is64) ebb.getShort(56) else ebb.getShort(44)).toInt() and 0xFFFF
                if (phoff <= 0L || phentsize <= 0 || phnum <= 0 || phnum > 256) return@use null

                val phTableBytes = ByteArray(phnum * phentsize)
                raf.seek(phoff)
                raf.readFully(phTableBytes)
                val pbb = ByteBuffer.wrap(phTableBytes).order(order)

                val loads = mutableListOf<Phdr>()
                var dynPhdr: Phdr? = null
                for (i in 0 until phnum) {
                    val off = i * phentsize
                    val phdr = if (is64) {
                        Phdr(
                            index = i,
                            headerOffset = off,
                            type = pbb.getInt(off),
                            flags = pbb.getInt(off + 4),
                            fileOffset = pbb.getLong(off + 8),
                            vaddr = pbb.getLong(off + 16),
                            paddr = pbb.getLong(off + 24),
                            fileSize = pbb.getLong(off + 32),
                            memSize = pbb.getLong(off + 40),
                            align = pbb.getLong(off + 48)
                        )
                    } else {
                        Phdr(
                            index = i,
                            headerOffset = off,
                            type = pbb.getInt(off),
                            fileOffset = pbb.getInt(off + 4).toLong() and 0xFFFFFFFFL,
                            vaddr = pbb.getInt(off + 8).toLong() and 0xFFFFFFFFL,
                            paddr = pbb.getInt(off + 12).toLong() and 0xFFFFFFFFL,
                            fileSize = pbb.getInt(off + 16).toLong() and 0xFFFFFFFFL,
                            memSize = pbb.getInt(off + 20).toLong() and 0xFFFFFFFFL,
                            flags = pbb.getInt(off + 24),
                            align = pbb.getInt(off + 28).toLong() and 0xFFFFFFFFL
                        )
                    }
                    if (phdr.type == PT_LOAD) loads.add(phdr)
                    if (phdr.type == PT_DYNAMIC) dynPhdr = phdr
                }

                val dyn = dynPhdr ?: return@use null
                if (dyn.fileSize <= 0L || dyn.fileSize > 4L * 1024L * 1024L) return@use null
                val dynBytes = ByteArray(dyn.fileSize.toInt())
                raf.seek(dyn.fileOffset)
                raf.readFully(dynBytes)
                val dbb = ByteBuffer.wrap(dynBytes).order(order)

                val entrySize = if (is64) 16 else 8
                val maxEntries = dynBytes.size / entrySize
                var strtabVaddr = -1L
                var sonameOff = -1L
                for (i in 0 until maxEntries) {
                    val pos = i * entrySize
                    val tag = if (is64) dbb.getLong(pos) else dbb.getInt(pos).toLong()
                    val value = if (is64) dbb.getLong(pos + 8) else (dbb.getInt(pos + 4).toLong() and 0xFFFFFFFFL)
                    if (tag == DT_NULL) break
                    when (tag) {
                        DT_STRTAB -> strtabVaddr = value
                        DT_SONAME -> sonameOff = value
                    }
                }
                if (strtabVaddr < 0L || sonameOff < 0L) return@use null

                val strtabFileOff = vaddrToFileOffset(loads, strtabVaddr) ?: return@use null
                val sonameFileOff = strtabFileOff + sonameOff
                if (sonameFileOff < 0L || sonameFileOff >= raf.length()) return@use null

                val probeLen = minOf(256L, raf.length() - sonameFileOff).toInt()
                val probe = ByteArray(probeLen)
                raf.seek(sonameFileOff)
                raf.readFully(probe)
                val name = readCString(probe, 0) ?: return@use null
                sonameFileOff to name
            }
        }.getOrNull()
    }

    private fun alignUp(value: Long, alignment: Long): Long {
        val rem = value % alignment
        return if (rem == 0L) value else value + (alignment - rem)
    }
}
