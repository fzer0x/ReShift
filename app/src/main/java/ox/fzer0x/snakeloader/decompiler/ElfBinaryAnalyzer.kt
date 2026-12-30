package ox.fzer0x.snakeloader.decompiler

import ox.fzer0x.snakeloader.ai.StaticAobScanner
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

/**
 * OOM-safe, PT_LOAD-accurate ELF64/ELF32 binary analyzer & ARM64 static XREF engine.
 *
 * Designed specifically for large Android native libraries (e.g. 150-300 MB `libUE4.so` / `libil2cpp.so`):
 * - Uses `RandomAccessFile` + 4 MB overlapping chunks (never loads the entire `.so` onto the JVM heap).
 * - Parses ELF `PT_LOAD` program headers to translate accurately between runtime RVAs (`p_vaddr`)
 *   and file offsets (`p_offset`) — critical when `.text` has a non-zero `vaddr - offset` delta
 *   (e.g. `0x4000` on Android 16KB-page-aligned `libUE4.so`).
 * - Resolves real ARM64 code XREFs (`ADRP + ADD` string references and `BL` call sites) and
 *   walks back to the enclosing function prologue to produce verified RVAs and AOB signatures.
 */
object ElfBinaryAnalyzer {

    private const val PT_LOAD = 1
    private const val PF_X = 0x1
    private const val PF_R = 0x4
    private const val CHUNK_SIZE = 4 * 1024 * 1024 // 4 MB

    data class LoadSegment(
        val fileOffset: Long,
        val fileSize: Long,
        val vaddr: Long,
        val memSize: Long,
        val flags: Int
    ) {
        val isExecutable: Boolean get() = (flags and PF_X) != 0
        val isReadable: Boolean get() = (flags and PF_R) != 0
        val vaddrDelta: Long get() = vaddr - fileOffset
    }

    data class ElfSegmentMap(
        val isElf: Boolean,
        val is64Bit: Boolean,
        val loadSegments: List<LoadSegment>
    ) {
        val executableSegments: List<LoadSegment>
            get() = loadSegments.filter { it.isExecutable && it.fileSize > 0L }

        val readableSegments: List<LoadSegment>
            get() = loadSegments.filter { it.isReadable && it.fileSize > 0L }

        fun vaddrToFileOffset(vaddr: Long): Long? {
            if (!isElf || loadSegments.isEmpty()) return vaddr.takeIf { it >= 0L }
            val seg = loadSegments.firstOrNull { vaddr >= it.vaddr && vaddr < it.vaddr + it.fileSize }
                ?: return null
            return seg.fileOffset + (vaddr - seg.vaddr)
        }

        fun fileOffsetToVaddr(fileOffset: Long): Long? {
            if (!isElf || loadSegments.isEmpty()) return fileOffset.takeIf { it >= 0L }
            val seg = loadSegments.firstOrNull { fileOffset >= it.fileOffset && fileOffset < it.fileOffset + it.fileSize }
                ?: return null
            return seg.vaddr + (fileOffset - seg.fileOffset)
        }
    }

    data class AobRvaMatch(
        val rva: Long,
        val fileOffset: Long,
        val matchedBytesHex: String
    )

    data class Arm64StringXref(
        val query: String,
        val encoding: String,
        val stringVaddr: Long,
        val xrefSiteRva: Long,
        val functionStartRva: Long,
        val prologueAob: String?
    )

    data class Arm64CallXref(
        val targetRva: Long,
        val callSiteRva: Long,
        val instruction: String,
        val callerFunctionRva: Long,
        val callerPrologueAob: String?
    )

    data class AnchorFunctionCandidate(
        val rva: Long,
        val deltaFromCenter: Long,
        val prologueAob: String,
        val previewHex: String
    )

    data class TwoHopCallerXref(
        val query: String,
        val encoding: String,
        val wrapperFunctionRva: Long,
        val callerFunctionRva: Long,
        val callSiteRva: Long,
        val callerPrologueAob: String?
    )

    data class AdaptiveAobResult(
        val pattern: String,
        val isUnique: Boolean,
        val hitCount: Int,
        val instructionCount: Int
    )

    /**
     * Parses ELF `PT_LOAD` program headers from disk using only a tiny header read (< 8 KB).
     */
    fun parseSegmentMap(file: File): ElfSegmentMap {
        if (!file.exists() || !file.isFile || file.length() < 64L) {
            return ElfSegmentMap(isElf = false, is64Bit = true, loadSegments = emptyList())
        }
        return runCatching {
            RandomAccessFile(file, "r").use { raf ->
                val ident = ByteArray(64)
                raf.readFully(ident)
                if (ident[0] != 0x7F.toByte() || ident[1] != 'E'.code.toByte() ||
                    ident[2] != 'L'.code.toByte() || ident[3] != 'F'.code.toByte()
                ) {
                    return@use ElfSegmentMap(isElf = false, is64Bit = true, loadSegments = emptyList())
                }

                val is64Bit = (ident[4].toInt() and 0xFF) == 2
                val isLittleEndian = (ident[5].toInt() and 0xFF) != 2
                val order = if (isLittleEndian) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN
                val hdr = ByteBuffer.wrap(ident).order(order)

                val phOff: Long
                val phEntSize: Int
                val phNum: Int
                if (is64Bit) {
                    phOff = hdr.getLong(32)
                    phEntSize = hdr.getShort(54).toInt() and 0xFFFF
                    phNum = hdr.getShort(56).toInt() and 0xFFFF
                } else {
                    phOff = hdr.getInt(28).toLong() and 0xFFFFFFFFL
                    phEntSize = hdr.getShort(42).toInt() and 0xFFFF
                    phNum = hdr.getShort(44).toInt() and 0xFFFF
                }

                if (phOff <= 0L || phEntSize <= 0 || phNum <= 0 || phNum > 128) {
                    return@use ElfSegmentMap(isElf = true, is64Bit = is64Bit, loadSegments = emptyList())
                }

                val phBytes = ByteArray(phEntSize * phNum)
                raf.seek(phOff)
                raf.readFully(phBytes)
                val phBuf = ByteBuffer.wrap(phBytes).order(order)

                val segments = mutableListOf<LoadSegment>()
                for (i in 0 until phNum) {
                    val base = i * phEntSize
                    val pType = phBuf.getInt(base)
                    if (pType != PT_LOAD) continue
                    if (is64Bit && phEntSize >= 56) {
                        val pFlags = phBuf.getInt(base + 4)
                        val pOffset = phBuf.getLong(base + 8)
                        val pVaddr = phBuf.getLong(base + 16)
                        val pFilesz = phBuf.getLong(base + 32)
                        val pMemsz = phBuf.getLong(base + 40)
                        segments.add(LoadSegment(pOffset, pFilesz, pVaddr, pMemsz, pFlags))
                    } else if (!is64Bit && phEntSize >= 32) {
                        val pOffset = phBuf.getInt(base + 4).toLong() and 0xFFFFFFFFL
                        val pVaddr = phBuf.getInt(base + 8).toLong() and 0xFFFFFFFFL
                        val pFilesz = phBuf.getInt(base + 16).toLong() and 0xFFFFFFFFL
                        val pMemsz = phBuf.getInt(base + 20).toLong() and 0xFFFFFFFFL
                        val pFlags = phBuf.getInt(base + 24)
                        segments.add(LoadSegment(pOffset, pFilesz, pVaddr, pMemsz, pFlags))
                    }
                }
                ElfSegmentMap(isElf = true, is64Bit = is64Bit, loadSegments = segments)
            }
        }.getOrElse {
            ElfSegmentMap(isElf = false, is64Bit = true, loadSegments = emptyList())
        }
    }

    /**
     * Reads [length] bytes at runtime virtual offset [rva] using `PT_LOAD` mapping (OOM-safe).
     */
    fun readBytesAtRva(file: File, rva: Long, length: Int, segmentMap: ElfSegmentMap = parseSegmentMap(file)): ByteArray? {
        if (!file.exists() || !file.isFile || rva < 0L || length <= 0) return null
        val fileOff = segmentMap.vaddrToFileOffset(rva) ?: return null
        val fileLen = file.length()
        if (fileOff < 0L || fileOff >= fileLen) return null
        val toRead = minOf(length.toLong(), fileLen - fileOff).toInt()
        if (toRead <= 0) return null
        return runCatching {
            val buf = ByteArray(toRead)
            RandomAccessFile(file, "r").use { raf ->
                raf.seek(fileOff)
                raf.readFully(buf)
            }
            buf
        }.getOrNull()
    }

    /**
     * Checks whether the bytes at [rva] look like a plausible ARM64 function entry:
     * - Standard ARM64 stack-frame prologue (`SUB SP`, `STP [SP, #-imm]!`, `PACIASP`/`BTI`), OR
     * - UE4 `DECLARE_FUNCTION(exec*)` UFunction thunk (`LDR X8, [X1, #imm]; CMP/CBZ/B`).
     */
    fun isPlausibleArm64Prologue(bytes: ByteArray): Boolean {
        if (bytes.size < 4) return false
        if (bytes.all { it == 0.toByte() }) return false
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val ins0 = bb.getInt(0)
        if (isArm64PrologueInstruction(ins0)) return true
        if (bytes.size >= 8) {
            val ins1 = bb.getInt(4)
            // UE4 exec* thunk: LDR X8, [X1, #imm] (0xF9400028 mask 0xFFC003FF) + CMP/CBZ/CBNZ/LDR
            val isLdrX8FromX1 = (ins0 and 0xFFC003FF.toInt()) == 0xF9400028.toInt()
            val isFollowupBranchOrCmp = ((ins1 and 0x7F000000) == 0x71000000) || // SUBS/CMP imm
                ((ins1 ushr 24) and 0x7E) == 0x34 || // CBZ/CBNZ
                ((ins1 and 0xFFC00000.toInt()) == 0xF9400000.toInt()) // LDR
            if (isLdrX8FromX1 && isFollowupBranchOrCmp) return true
        }
        return false
    }

    /**
     * Extended function-entry check that accepts:
     * 1. Standard ARM64 stack-frame prologues & UE4 `exec*` thunks ([isPlausibleArm64Prologue]), OR
     * 2. Clang `-O3` leaf / getter / tail-call functions that omit a stack frame, provided:
     *    - [rva] is 4-byte aligned inside an executable `PT_LOAD` segment,
     *    - the instruction at [rva] is a non-padding, non-trap ARM64 instruction, AND
     *    - the immediately preceding instruction (`rva - 4`) is a clear function boundary
     *      (`RET`, `RETAA`, `B`, `BL <noreturn>`, `NOP`, `BRK`, or zero padding).
     */
    fun isPlausibleArm64FunctionEntry(
        file: File,
        rva: Long,
        segmentMap: ElfSegmentMap = parseSegmentMap(file)
    ): Boolean {
        if (rva <= 0x1000L || (rva and 3L) != 0L) return false
        val bytes = readBytesAtRva(file, rva, 16, segmentMap) ?: return false
        if (bytes.size < 4) return false
        if (isPlausibleArm64Prologue(bytes)) return true

        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val ins0 = bb.getInt(0)
        // Reject padding / traps / immediate returns as standalone entry without boundary context
        if (ins0 == 0x00000000 || ins0 == 0xD503201F.toInt() || (ins0 and 0xFFE0001F.toInt()) == 0xD4200000.toInt()) {
            return false
        }
        // Check preceding instruction for a genuine function boundary
        val prevBytes = readBytesAtRva(file, rva - 4L, 4, segmentMap) ?: return false
        if (prevBytes.size < 4) return false
        val prevIns = ByteBuffer.wrap(prevBytes).order(ByteOrder.LITTLE_ENDIAN).getInt(0)
        return isFunctionBoundaryPrev(prevIns)
    }

    /**
     * Generates an adaptive, update-resilient ARM64 AOB signature at [rva] by expanding the window
     * (`6 -> 10 -> 14 -> 18 -> 24` instructions, stopping cleanly at function end `RET`/`RETAA`/zero-pad)
     * until the signature matches **uniquely** (`hits == 1 && hits[0].rva == rva`) in executable segments.
     */
    fun generateAdaptiveUniqueArm64Aob(
        file: File,
        rva: Long,
        segmentMap: ElfSegmentMap = parseSegmentMap(file),
        candidateLengths: IntArray = intArrayOf(6, 10, 14, 18, 24)
    ): AdaptiveAobResult? {
        if (!file.exists() || !file.isFile || rva <= 0x1000L) return null
        val maxWantedIns = candidateLengths.maxOrNull() ?: 24
        val rawBytes = readBytesAtRva(file, rva, maxWantedIns * 4, segmentMap) ?: return null
        if (rawBytes.size < 8) return null

        val bb = ByteBuffer.wrap(rawBytes).order(ByteOrder.LITTLE_ENDIAN)
        val availableIns = rawBytes.size / 4
        var usableIns = 0
        for (i in 0 until availableIns) {
            val ins = bb.getInt(i * 4)
            if (ins == 0x00000000) break
            usableIns = i + 1
            // Include RET/RETAA as the final instruction of the function, then stop so we never bleed into the next function
            if (i > 0 && (ins == 0xD65F03C0.toInt() || ins == 0xD65F0FFF.toInt())) break
        }
        if (usableIns < 2) return null

        val lengthsToTry = LinkedHashSet<Int>()
        for (len in candidateLengths) {
            lengthsToTry.add(minOf(len, usableIns))
        }

        var bestFallback: AdaptiveAobResult? = null
        val triedPatterns = HashSet<String>()

        for (len in lengthsToTry) {
            val pattern = StaticAobScanner.generateArm64AobSignature(rawBytes, len)
            if (pattern.isBlank() || !triedPatterns.add(pattern)) continue

            val fixedBytes = pattern.split(' ').count { it != "??" }
            if (fixedBytes < 8 && len < usableIns) continue

            val hits = scanAobRvas(
                file = file,
                patternHex = pattern,
                maxResults = 2,
                executableOnly = true,
                segmentMap = segmentMap
            )
            if (hits.size == 1 && hits[0].rva == rva) {
                return AdaptiveAobResult(
                    pattern = pattern,
                    isUnique = true,
                    hitCount = 1,
                    instructionCount = len
                )
            }
            if (hits.any { it.rva == rva }) {
                val candidate = AdaptiveAobResult(
                    pattern = pattern,
                    isUnique = false,
                    hitCount = hits.size,
                    instructionCount = len
                )
                if (bestFallback == null || candidate.instructionCount > bestFallback.instructionCount) {
                    bestFallback = candidate
                }
            }
        }

        if (bestFallback != null) return bestFallback
        val fallbackLen = minOf(6, usableIns)
        val fallbackPattern = StaticAobScanner.generateArm64AobSignature(rawBytes, fallbackLen)
        return if (fallbackPattern.isNotBlank()) {
            AdaptiveAobResult(pattern = fallbackPattern, isUnique = false, hitCount = 0, instructionCount = fallbackLen)
        } else null
    }

    /**
     * Chunked, OOM-safe wildcard AOB scan that returns true runtime RVAs (`p_vaddr`) instead of raw file offsets.
     */
    fun scanAobRvas(
        file: File,
        patternHex: String,
        maxResults: Int = 10,
        executableOnly: Boolean = false,
        segmentMap: ElfSegmentMap = parseSegmentMap(file)
    ): List<AobRvaMatch> {
        if (!file.exists() || !file.isFile) return emptyList()
        val pattern = runCatching { StaticAobScanner.parsePattern(patternHex) }.getOrNull() ?: return emptyList()
        if (pattern.isEmpty()) return emptyList()
        val firstNonWildcardIdx = pattern.indexOfFirst { !it.isWildcard }
        if (firstNonWildcardIdx < 0) return emptyList()
        val anchorByte = pattern[firstNonWildcardIdx].value

        val ranges: List<Pair<Long, Long>> = if (executableOnly && segmentMap.executableSegments.isNotEmpty()) {
            segmentMap.executableSegments.map { it.fileOffset to (it.fileOffset + it.fileSize) }
        } else {
            listOf(0L to file.length())
        }

        val matches = mutableListOf<AobRvaMatch>()
        val overlap = pattern.size - 1
        val buffer = ByteArray(CHUNK_SIZE + overlap)

        runCatching {
            RandomAccessFile(file, "r").use { raf ->
                val fileLen = raf.length()
                for ((rangeStart, rawEnd) in ranges) {
                    val rangeEnd = minOf(rawEnd, fileLen)
                    var filePos = rangeStart
                    while (filePos < rangeEnd && matches.size < maxResults) {
                        val toRead = minOf(buffer.size.toLong(), rangeEnd - filePos).toInt()
                        if (toRead < pattern.size) break
                        raf.seek(filePos)
                        raf.readFully(buffer, 0, toRead)

                        val limit = toRead - pattern.size
                        var i = 0
                        while (i <= limit && matches.size < maxResults) {
                            if (buffer[i + firstNonWildcardIdx] == anchorByte) {
                                var allMatch = true
                                for (j in pattern.indices) {
                                    val pb = pattern[j]
                                    if (!pb.isWildcard && buffer[i + j] != pb.value) {
                                        allMatch = false
                                        break
                                    }
                                }
                                if (allMatch) {
                                    val absFileOff = filePos + i
                                    val rva = segmentMap.fileOffsetToVaddr(absFileOff) ?: absFileOff
                                    val matchedHex = buildString {
                                        for (j in pattern.indices) {
                                            if (j > 0) append(' ')
                                            append(String.format(Locale.US, "%02X", buffer[i + j].toInt() and 0xFF))
                                        }
                                    }
                                    matches.add(AobRvaMatch(rva = rva, fileOffset = absFileOff, matchedBytesHex = matchedHex))
                                }
                            }
                            i++
                        }

                        if (filePos + toRead >= rangeEnd) break
                        filePos += CHUNK_SIZE
                    }
                }
            }
        }
        return matches
    }

    /**
     * Finds real ARM64 code cross-references (`ADRP Xd, page` + `ADD Xm, Xd, #pageoff`) in `.text`
     * pointing to UTF-8 or UTF-16LE (UE4 `TEXT(...)`) occurrences of [query] in `.rodata`/data segments,
     * and walks back to each enclosing function's start RVA + prologue AOB.
     */
    fun findCodeXrefsToString(
        file: File,
        query: String,
        maxResults: Int = 12,
        segmentMap: ElfSegmentMap = parseSegmentMap(file)
    ): List<Arm64StringXref> {
        if (!file.exists() || !file.isFile || query.length < 3 || !segmentMap.is64Bit) return emptyList()
        val execSegs = segmentMap.executableSegments
        if (execSegs.isEmpty()) return emptyList()

        // 1. Collect candidate string VAddrs (both UTF-8 and UTF-16LE for UE4 FString literals)
        data class StringHit(val vaddr: Long, val encoding: String)
        val stringHits = mutableListOf<StringHit>()

        val utf8Pattern = query.toByteArray(Charsets.UTF_8)
            .joinToString(" ") { String.format(Locale.US, "%02X", it.toInt() and 0xFF) }
        scanAobRvas(file, utf8Pattern, maxResults = 16, executableOnly = false, segmentMap = segmentMap)
            .forEach { stringHits.add(StringHit(it.rva, "UTF-8")) }

        if (query.length <= 48) {
            val utf16Pattern = query.toByteArray(Charsets.UTF_16LE)
                .joinToString(" ") { String.format(Locale.US, "%02X", it.toInt() and 0xFF) }
            scanAobRvas(file, utf16Pattern, maxResults = 12, executableOnly = false, segmentMap = segmentMap)
                .forEach { stringHits.add(StringHit(it.rva, "UTF-16LE")) }
        }

        if (stringHits.isEmpty()) return emptyList()

        // Index by 4KB page -> list of (pageOffset, StringHit)
        val pageMap = HashMap<Long, MutableList<Pair<Int, StringHit>>>()
        for (hit in stringHits) {
            val page = hit.vaddr and -4096L
            val pageOff = (hit.vaddr and 0xFFFL).toInt()
            pageMap.getOrPut(page) { mutableListOf() }.add(pageOff to hit)
        }

        // 2. Scan executable segments chunked for ADRP + ADD pairs targeting any candidate string page+offset
        val results = mutableListOf<Arm64StringXref>()
        val seenFuncRvas = HashSet<Long>()
        val overlap = 32 // 8 instructions lookahead overlap
        val buffer = ByteArray(CHUNK_SIZE + overlap)

        runCatching {
            RandomAccessFile(file, "r").use { raf ->
                val fileLen = raf.length()
                for (seg in execSegs) {
                    val segEnd = minOf(seg.fileOffset + seg.fileSize, fileLen)
                    var filePos = seg.fileOffset
                    while (filePos < segEnd && results.size < maxResults) {
                        val toRead = minOf(buffer.size.toLong(), segEnd - filePos).toInt()
                        val alignedRead = toRead and -4
                        if (alignedRead < 8) break
                        raf.seek(filePos)
                        raf.readFully(buffer, 0, alignedRead)

                        val bb = ByteBuffer.wrap(buffer, 0, alignedRead).order(ByteOrder.LITTLE_ENDIAN)
                        val insCount = alignedRead / 4
                        val scanLimit = minOf(insCount, CHUNK_SIZE / 4)

                        for (idx in 0 until scanLimit) {
                            if (results.size >= maxResults) break
                            val ins = bb.getInt(idx * 4)
                            // ADRP: op(bit31)=1, bits[28:24]=10000 -> (ins & 0x9F000000) == 0x90000000
                            if ((ins and 0x9F000000.toInt()) != 0x90000000.toInt()) continue

                            val pc = seg.vaddr + ((filePos - seg.fileOffset) + idx * 4L)
                            val targetPage = decodeAdrpTargetPage(pc, ins)
                            val pageTargets = pageMap[targetPage] ?: continue
                            val adrpRd = ins and 0x1F

                            // Look ahead up to 8 instructions for ADD Xm, Xd, #imm12 (unshifted)
                            val lookEnd = minOf(insCount, idx + 9)
                            for (k in (idx + 1) until lookEnd) {
                                val nextIns = bb.getInt(k * 4)
                                // ADD (immediate, 64-bit, shift=0): bits[31:22] = 1001000100 -> (nextIns & 0xFFC00000) == 0x91000000
                                if ((nextIns and 0xFFC00000.toInt()) == 0x91000000.toInt()) {
                                    val rn = (nextIns ushr 5) and 0x1F
                                    if (rn == adrpRd) {
                                        val imm12 = (nextIns ushr 10) and 0xFFF
                                        val matched = pageTargets.firstOrNull { (off, _) -> off == imm12 }
                                        if (matched != null) {
                                            val xrefSiteRva = pc
                                            val funcStart = findEnclosingFunctionStart(raf, seg, xrefSiteRva) ?: xrefSiteRva
                                            if (seenFuncRvas.add(funcStart)) {
                                                val prologueBytes = readBytesAtRva(file, funcStart, 24, segmentMap)
                                                val aob = prologueBytes?.let {
                                                    StaticAobScanner.generateArm64AobSignature(it, 6).takeIf { s -> s.isNotBlank() }
                                                }
                                                results.add(
                                                    Arm64StringXref(
                                                        query = query,
                                                        encoding = matched.second.encoding,
                                                        stringVaddr = matched.second.vaddr,
                                                        xrefSiteRva = xrefSiteRva,
                                                        functionStartRva = funcStart,
                                                        prologueAob = aob
                                                    )
                                                )
                                            }
                                            break
                                        }
                                    }
                                }
                                // Stop lookahead if register adrpRd is clobbered by another instruction writing to Rd
                                val nextRd = nextIns and 0x1F
                                if (nextRd == adrpRd && (nextIns and 0x9F000000.toInt()) == 0x90000000.toInt()) {
                                    break
                                }
                            }
                        }

                        if (filePos + toRead >= segEnd) break
                        filePos += CHUNK_SIZE
                    }
                }
            }
        }
        return results
    }

    /**
     * Scans executable segments for ARM64 `BL` / `B` direct branch instructions calling [targetRva].
     */
    fun findCodeXrefsToRva(
        file: File,
        targetRva: Long,
        maxResults: Int = 15,
        segmentMap: ElfSegmentMap = parseSegmentMap(file)
    ): List<Arm64CallXref> {
        if (!file.exists() || !file.isFile || targetRva <= 0x1000L || !segmentMap.is64Bit) return emptyList()
        val execSegs = segmentMap.executableSegments
        if (execSegs.isEmpty()) return emptyList()

        val results = mutableListOf<Arm64CallXref>()
        val buffer = ByteArray(CHUNK_SIZE)

        runCatching {
            RandomAccessFile(file, "r").use { raf ->
                val fileLen = raf.length()
                for (seg in execSegs) {
                    val segEnd = minOf(seg.fileOffset + seg.fileSize, fileLen)
                    var filePos = seg.fileOffset
                    while (filePos < segEnd && results.size < maxResults) {
                        val toRead = minOf(buffer.size.toLong(), segEnd - filePos).toInt()
                        val alignedRead = toRead and -4
                        if (alignedRead < 4) break
                        raf.seek(filePos)
                        raf.readFully(buffer, 0, alignedRead)

                        val bb = ByteBuffer.wrap(buffer, 0, alignedRead).order(ByteOrder.LITTLE_ENDIAN)
                        val insCount = alignedRead / 4
                        for (idx in 0 until insCount) {
                            if (results.size >= maxResults) break
                            val ins = bb.getInt(idx * 4)
                            val op6 = (ins ushr 26) and 0x3F
                            if (op6 != 0x25 && op6 != 0x05) continue // BL (0x25) or B (0x05)

                            val pc = seg.vaddr + ((filePos - seg.fileOffset) + idx * 4L)
                            val imm26 = signExtend(ins and 0x03FFFFFF, 26)
                            val branchTarget = pc + (imm26 shl 2)
                            if (branchTarget == targetRva) {
                                val callerStart = findEnclosingFunctionStart(raf, seg, pc) ?: pc
                                val prologueBytes = readBytesAtRva(file, callerStart, 24, segmentMap)
                                val aob = prologueBytes?.let {
                                    StaticAobScanner.generateArm64AobSignature(it, 6).takeIf { s -> s.isNotBlank() }
                                }
                                results.add(
                                    Arm64CallXref(
                                        targetRva = targetRva,
                                        callSiteRva = pc,
                                        instruction = if (op6 == 0x25) "BL" else "B",
                                        callerFunctionRva = callerStart,
                                        callerPrologueAob = aob
                                    )
                                )
                            }
                        }

                        if (filePos + toRead >= segEnd) break
                        filePos += CHUNK_SIZE
                    }
                }
            }
        }
        return results
    }

    /**
     * Scans a bounded window `[centerRva - windowBytes, centerRva + windowBytes]` in `.text`
     * for ARM64 function prologues (useful when resolving stripped virtual methods via neighbor-RVA shift anchors).
     */
    fun scanProloguesAroundAnchor(
        file: File,
        centerRva: Long,
        windowBytes: Int = 0x4000,
        maxResults: Int = 24,
        segmentMap: ElfSegmentMap = parseSegmentMap(file)
    ): List<AnchorFunctionCandidate> {
        if (!file.exists() || !file.isFile || centerRva <= 0x1000L || !segmentMap.is64Bit) return emptyList()
        val seg = segmentMap.executableSegments.firstOrNull {
            centerRva >= it.vaddr && centerRva < it.vaddr + it.fileSize
        } ?: return emptyList()

        val clampedWindow = windowBytes.coerceIn(0x200, 0x20000)
        val startRva = maxOf(seg.vaddr, (centerRva - clampedWindow) and -4L)
        val endRva = minOf(seg.vaddr + seg.fileSize - 24L, (centerRva + clampedWindow) and -4L)
        val len = (endRva - startRva).toInt()
        if (len < 24) return emptyList()

        val bytes = readBytesAtRva(file, startRva, len, segmentMap) ?: return emptyList()
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val candidates = mutableListOf<AnchorFunctionCandidate>()

        val insCount = bytes.size / 4
        var idx = 0
        while (idx < insCount - 6) {
            val ins = bb.getInt(idx * 4)
            val prevIns = if (idx > 0) bb.getInt((idx - 1) * 4) else 0
            val looksLikeBoundary = idx == 0 || isFunctionBoundaryPrev(prevIns)
            if (isStrongArm64Prologue(ins) && looksLikeBoundary) {
                val funcRva = startRva + idx * 4L
                val slice = bytes.copyOfRange(idx * 4, minOf(bytes.size, idx * 4 + 24))
                val aob = StaticAobScanner.generateArm64AobSignature(slice, 6)
                val rawHex = slice.take(16).joinToString(" ") { String.format(Locale.US, "%02X", it.toInt() and 0xFF) }
                candidates.add(
                    AnchorFunctionCandidate(
                        rva = funcRva,
                        deltaFromCenter = funcRva - centerRva,
                        prologueAob = aob,
                        previewHex = rawHex
                    )
                )
                idx += 4 // skip past prologue body
                continue
            }
            idx++
        }

        return candidates
            .sortedBy { kotlin.math.abs(it.deltaFromCenter) }
            .take(maxResults)
    }

    /**
     * 2-Hop ARM64 Call-Graph Resolver:
     * `String(query)` --(ADRP+ADD)--> `WrapperFunction` --(BL/B)--> `CallerFunction`.
     *
     * Solves stripped C++ virtual functions that invoke Blueprint/reflection wrappers
     * (e.g. UE4 `"ReceiveDrawHUD"` -> `AHUD::ReceiveDrawHUD` -> `AHUD::DrawHUD`) generically.
     */
    fun findTwoHopCallersOfString(
        file: File,
        query: String,
        maxWrappers: Int = 4,
        maxCallersPerWrapper: Int = 6,
        segmentMap: ElfSegmentMap = parseSegmentMap(file)
    ): List<TwoHopCallerXref> {
        val hop1 = findCodeXrefsToString(file, query, maxResults = maxWrappers, segmentMap = segmentMap)
            .ifEmpty { findIndirectDataXrefsToString(file, query, maxResults = maxWrappers, segmentMap = segmentMap) }
        if (hop1.isEmpty()) return emptyList()

        val results = mutableListOf<TwoHopCallerXref>()
        val seenCallers = HashSet<Long>()
        for (wrapper in hop1) {
            val callers = findCodeXrefsToRva(
                file = file,
                targetRva = wrapper.functionStartRva,
                maxResults = maxCallersPerWrapper,
                segmentMap = segmentMap
            )
            for (c in callers) {
                if (c.callerFunctionRva != wrapper.functionStartRva && seenCallers.add(c.callerFunctionRva)) {
                    results.add(
                        TwoHopCallerXref(
                            query = query,
                            encoding = wrapper.encoding,
                            wrapperFunctionRva = wrapper.functionStartRva,
                            callerFunctionRva = c.callerFunctionRva,
                            callSiteRva = c.callSiteRva,
                            callerPrologueAob = c.callerPrologueAob
                        )
                    )
                }
            }
        }
        return results
    }

    /**
     * Indirect `.data.rel.ro` Pointer-XREF Resolver for UE4/C++ static metadata structs:
     * `String(query)` <--(8-byte ptr in RW-/R-- data)-- `MetadataStruct` <--(ADRP+ADD in .text)-- `Function`.
     */
    fun findIndirectDataXrefsToString(
        file: File,
        query: String,
        maxResults: Int = 8,
        segmentMap: ElfSegmentMap = parseSegmentMap(file)
    ): List<Arm64StringXref> {
        if (!file.exists() || !file.isFile || query.length < 3 || !segmentMap.is64Bit) return emptyList()
        val execSegs = segmentMap.executableSegments
        val dataSegs = segmentMap.loadSegments.filter { !it.isExecutable && it.isReadable && it.fileSize > 0L }
        if (execSegs.isEmpty() || dataSegs.isEmpty()) return emptyList()

        val utf8Pattern = query.toByteArray(Charsets.UTF_8)
            .joinToString(" ") { String.format(Locale.US, "%02X", it.toInt() and 0xFF) }
        val strVaddrs = scanAobRvas(file, utf8Pattern, maxResults = 8, executableOnly = false, segmentMap = segmentMap)
            .map { it.rva }
            .toSet()
        if (strVaddrs.isEmpty()) return emptyList()

        // Step 1: Scan data segments for 8-byte aligned pointers equal to any string VAddr
        val pointerVaddrs = LinkedHashSet<Long>()
        val buffer = ByteArray(CHUNK_SIZE)
        runCatching {
            RandomAccessFile(file, "r").use { raf ->
                val fileLen = raf.length()
                for (seg in dataSegs) {
                    val segEnd = minOf(seg.fileOffset + seg.fileSize, fileLen)
                    var filePos = seg.fileOffset
                    while (filePos < segEnd && pointerVaddrs.size < 12) {
                        val toRead = minOf(buffer.size.toLong(), segEnd - filePos).toInt()
                        val aligned = toRead and -8
                        if (aligned < 8) break
                        raf.seek(filePos)
                        raf.readFully(buffer, 0, aligned)
                        val bb = ByteBuffer.wrap(buffer, 0, aligned).order(ByteOrder.LITTLE_ENDIAN)
                        var off = 0
                        while (off < aligned && pointerVaddrs.size < 12) {
                            val ptrVal = bb.getLong(off)
                            if (ptrVal in strVaddrs) {
                                val slotVaddr = seg.vaddr + (filePos - seg.fileOffset) + off
                                pointerVaddrs.add(slotVaddr)
                            }
                            off += 8
                        }
                        if (filePos + toRead >= segEnd) break
                        filePos += CHUNK_SIZE
                    }
                }
            }
        }
        if (pointerVaddrs.isEmpty()) return emptyList()

        // Step 2: Index pointer slot pages and scan .text for ADRP+ADD referencing any slot (or within -0x40 struct base)
        val pageMap = HashMap<Long, MutableList<Long>>()
        for (pv in pointerVaddrs) {
            pageMap.getOrPut(pv and -4096L) { mutableListOf() }.add(pv)
        }

        val results = mutableListOf<Arm64StringXref>()
        val seenFuncs = HashSet<Long>()
        val execBuf = ByteArray(CHUNK_SIZE + 32)
        runCatching {
            RandomAccessFile(file, "r").use { raf ->
                val fileLen = raf.length()
                for (seg in execSegs) {
                    val segEnd = minOf(seg.fileOffset + seg.fileSize, fileLen)
                    var filePos = seg.fileOffset
                    while (filePos < segEnd && results.size < maxResults) {
                        val toRead = minOf(execBuf.size.toLong(), segEnd - filePos).toInt()
                        val alignedRead = toRead and -4
                        if (alignedRead < 8) break
                        raf.seek(filePos)
                        raf.readFully(execBuf, 0, alignedRead)
                        val bb = ByteBuffer.wrap(execBuf, 0, alignedRead).order(ByteOrder.LITTLE_ENDIAN)
                        val insCount = alignedRead / 4
                        val scanLimit = minOf(insCount, CHUNK_SIZE / 4)

                        for (idx in 0 until scanLimit) {
                            if (results.size >= maxResults) break
                            val ins = bb.getInt(idx * 4)
                            if ((ins and 0x9F000000.toInt()) != 0x90000000.toInt()) continue
                            val pc = seg.vaddr + ((filePos - seg.fileOffset) + idx * 4L)
                            val targetPage = decodeAdrpTargetPage(pc, ins)
                            val slots = pageMap[targetPage] ?: continue
                            val adrpRd = ins and 0x1F
                            val lookEnd = minOf(insCount, idx + 9)
                            for (k in (idx + 1) until lookEnd) {
                                val nextIns = bb.getInt(k * 4)
                                if ((nextIns and 0xFFC00000.toInt()) == 0x91000000.toInt() && ((nextIns ushr 5) and 0x1F) == adrpRd) {
                                    val imm12 = (nextIns ushr 10) and 0xFFF
                                    val refAddr = targetPage + imm12
                                    val matchedSlot = slots.firstOrNull { slot -> refAddr <= slot && (slot - refAddr) <= 0x40L }
                                    if (matchedSlot != null) {
                                        val funcStart = findEnclosingFunctionStart(raf, seg, pc) ?: pc
                                        if (seenFuncs.add(funcStart)) {
                                            val prologueBytes = readBytesAtRva(file, funcStart, 24, segmentMap)
                                            val aob = prologueBytes?.let {
                                                StaticAobScanner.generateArm64AobSignature(it, 6).takeIf { s -> s.isNotBlank() }
                                            }
                                            results.add(
                                                Arm64StringXref(
                                                    query = query,
                                                    encoding = "PTR->UTF-8",
                                                    stringVaddr = matchedSlot,
                                                    xrefSiteRva = pc,
                                                    functionStartRva = funcStart,
                                                    prologueAob = aob
                                                )
                                            )
                                        }
                                        break
                                    }
                                }
                            }
                        }
                        if (filePos + toRead >= segEnd) break
                        filePos += CHUNK_SIZE
                    }
                }
            }
        }
        return results
    }

    /**
     * Reads up to [maxInstructions] of a candidate ARM64 function at [funcRva] and returns
     * all direct `BL` / `B` target RVAs (stopping at the first `RET`), enabling symbol-annotated
     * call-graph fingerprinting against the reflection dump.
     */
    fun extractFunctionCallees(
        file: File,
        funcRva: Long,
        maxInstructions: Int = 48,
        segmentMap: ElfSegmentMap = parseSegmentMap(file)
    ): List<Long> {
        val bytes = readBytesAtRva(file, funcRva, maxInstructions * 4, segmentMap) ?: return emptyList()
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val count = bytes.size / 4
        val callees = LinkedHashSet<Long>()
        for (i in 0 until count) {
            val ins = bb.getInt(i * 4)
            if (i > 0 && (ins == 0xD65F03C0.toInt() || ins == 0xD65F0FFF.toInt())) break // RET / RETAA
            val op6 = (ins ushr 26) and 0x3F
            if (op6 == 0x25 || op6 == 0x05) { // BL / B
                val pc = funcRva + i * 4L
                val imm26 = signExtend(ins and 0x03FFFFFF, 26)
                val target = pc + (imm26 shl 2)
                if (target > 0x1000L) callees.add(target)
            }
        }
        return callees.toList()
    }

    /**
     * Auto-calibrates UE4 Blueprint VM & runtime helper RVAs (`FFrame::StepCompiledIn`, `P_FINISH`,
     * `FString::~FString`, `FMemory::Free`, etc.) by sampling [sampleExecRvas] from a UE4 reflection dump.
     * Any `BL` target called by 3 or more distinct `exec*` thunks is classified as a shared VM/runtime helper.
     */
    fun calibrateUe4VmHelpers(
        file: File,
        sampleExecRvas: List<Long>,
        segmentMap: ElfSegmentMap = parseSegmentMap(file)
    ): Set<Long> {
        if (!file.exists() || !file.isFile || !segmentMap.is64Bit || sampleExecRvas.size < 4) return emptySet()
        val freq = HashMap<Long, Int>()
        val distinct = sampleExecRvas.distinct().filter { it > 0x10000L }
        // Spread samples evenly across ALL classes (Engine, CoreUObject, Game/Lua, UMG, etc.)
        // so module-specific destructors like ~FLuaValue / ~FString are always captured!
        val maxSamples = 240
        val step = maxOf(1, distinct.size / maxSamples)
        var taken = 0
        var i = 0
        while (i < distinct.size && taken < maxSamples) {
            val callees = extractFunctionCallees(file, distinct[i], maxInstructions = 200, segmentMap = segmentMap)
            for (target in callees) {
                freq[target] = (freq[target] ?: 0) + 1
            }
            taken++
            i += step
        }
        return freq.filterValues { it >= 3 }.keys
    }

    /**
     * Unwraps a UE4 `UFunction::Func` Blueprint VM thunk (`void execFoo(UObject*, FFrame&, void*)`)
     * into its underlying real C++ native function RVA.
     *
     * Handles both:
     * 1. Zero-arg / tail-call thunks (`LDR X8, [X1, #imm]; ... B <nativeFunc>`)
     * 2. Multi-arg thunks (`BL StepCompiledIn...; BL P_FINISH; BL <nativeFunc>; ... RET`)
     *
     * Returns `null` if [execRva] is not a UE4 `exec*` thunk or dispatches virtually (`BLR`).
     */
    fun unwrapUe4ExecThunk(
        file: File,
        execRva: Long,
        vmHelpers: Set<Long>,
        segmentMap: ElfSegmentMap = parseSegmentMap(file)
    ): Long? {
        if (!file.exists() || !file.isFile || !segmentMap.is64Bit || execRva <= 0x10000L) return null
        val bytes = readBytesAtRva(file, execRva, 1024, segmentMap) ?: return null
        if (bytes.size < 16) return null
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val insCount = bytes.size / 4

        // Case 1: 0-arg / tail-call UE4 exec* thunk (starts with LDR X8, [X1, #imm] and tail-calls via B <native>)
        val ins0 = bb.getInt(0)
        if ((ins0 and 0xFFC003FF.toInt()) == 0xF9400028.toInt()) {
            val limit = minOf(insCount, 24)
            for (i in 1 until limit) {
                val ins = bb.getInt(i * 4)
                val op6 = (ins ushr 26) and 0x3F
                if (op6 == 0x05) { // B <target>
                    val pc = execRva + i * 4L
                    val imm26 = signExtend(ins and 0x03FFFFFF, 26)
                    val target = pc + (imm26 shl 2)
                    if (target > 0x10000L && kotlin.math.abs(target - execRva) > 0x100L && target !in vmHelpers) {
                        val targetBytes = readBytesAtRva(file, target, 16, segmentMap)
                        if (targetBytes != null && isPlausibleArm64Prologue(targetBytes)) {
                            return target
                        }
                    }
                }
            }
        }

        // Case 2: Multi-arg UE4 exec* thunk calling shared VM helpers (StepCompiledIn / P_FINISH)
        if (vmHelpers.isEmpty()) return null
        val blTargets = mutableListOf<Pair<Int, Long>>()
        var hasVmCall = false
        for (i in 0 until insCount) {
            val ins = bb.getInt(i * 4)
            if (i > 0 && (ins == 0xD65F03C0.toInt() || ins == 0xD65F0FFF.toInt())) break // RET
            val op6 = (ins ushr 26) and 0x3F
            if (op6 == 0x25) { // BL
                val pc = execRva + i * 4L
                val imm26 = signExtend(ins and 0x03FFFFFF, 26)
                val target = pc + (imm26 shl 2)
                if (target > 0x10000L) {
                    if (target in vmHelpers) hasVmCall = true
                    blTargets.add(i to target)
                }
            }
        }
        if (!hasVmCall) return null

        // Any target called 2+ times inside the SAME exec* thunk is a param helper or destructor, never the C++ method!
        val localCounts = blTargets.groupingBy { it.second }.eachCount()
        val nonVmCalls = blTargets
            .filter { (_, tgt) -> tgt !in vmHelpers && (localCounts[tgt] ?: 0) == 1 }
            .map { it.second }
            .distinct()
        if (nonVmCalls.isEmpty()) return null

        // Pick the unique valid ARM64 prologue target (if multiple exist, pick the first after VM param reads,
        // NOT the trailing cleanup destructor!)
        val validPrologueTargets = nonVmCalls.filter { tgt ->
            val tb = readBytesAtRva(file, tgt, 16, segmentMap)
            tb != null && isPlausibleArm64Prologue(tb)
        }
        return validPrologueTargets.firstOrNull()
    }

    /**
     * Checks whether the ARM64 function at [funcRva] accesses a 64-bit pointer field at [fieldOffset]
     * (`LDR Xt, [Xn, #fieldOffset]`), useful for fingerprinting stripped C++ virtuals like `AHUD::DrawHUD`
     * that access `AHUD::Canvas` (`+0x270`).
     */
    fun functionAccessesFieldOffset(
        file: File,
        funcRva: Long,
        fieldOffset: Int,
        maxInstructions: Int = 120,
        segmentMap: ElfSegmentMap = parseSegmentMap(file)
    ): Boolean = fieldAccessInstructionIndex(file, funcRva, fieldOffset, maxInstructions, segmentMap) >= 0

    /**
     * Decodes the byte offset of an ARM64 unsigned-immediate load/store instruction
     * (`LDR`/`STR` 8/16/32/64-bit GP or FP/SIMD, ignoring SP-based stack accesses where `Rn == 31`).
     * Returns `null` if [ins] is not an object-field unsigned-immediate load/store.
     */
    internal fun decodeArm64UnsignedImmFieldOffset(ins: Int): Int? {
        // Unsigned-offset Load/Store encoding: bits[29:27] == 111, bits[25:24] == 01 -> (ins & 0x3B000000) == 0x39000000
        if ((ins and 0x3B000000) != 0x39000000) return null
        val rn = (ins ushr 5) and 0x1F
        if (rn == 31) return null // Ignore SP-relative stack slot accesses
        val size = (ins ushr 30) and 0x3
        val isSimd = ((ins ushr 26) and 0x1) == 1
        val opc = (ins ushr 22) and 0x3
        val shift = if (isSimd && size == 0 && (opc and 0x2) != 0) 4 else size // 128-bit Q regs use scale 16
        val imm12 = (ins ushr 10) and 0xFFF
        val byteOffset = imm12 shl shift
        return if (byteOffset > 0) byteOffset else null
    }

    /**
     * Returns the earliest instruction index (0-based) where [funcRva] accesses [fieldOffset] via any
     * ARM64 unsigned-immediate `LDR`/`STR` (64-bit X/D, 32-bit W/S, 16-bit H, 8-bit B),
     * or `-1` if not found before `RET` / [maxInstructions].
     */
    fun fieldAccessInstructionIndex(
        file: File,
        funcRva: Long,
        fieldOffset: Int,
        maxInstructions: Int = 120,
        segmentMap: ElfSegmentMap = parseSegmentMap(file)
    ): Int {
        if (fieldOffset <= 0 || fieldOffset > 0x7FFF) return -1
        val bytes = readBytesAtRva(file, funcRva, maxInstructions * 4, segmentMap) ?: return -1
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val count = bytes.size / 4
        for (i in 0 until count) {
            val ins = bb.getInt(i * 4)
            if (i > 0 && (ins == 0xD65F03C0.toInt() || ins == 0xD65F0FFF.toInt())) break
            if (decodeArm64UnsignedImmFieldOffset(ins) == fieldOffset) {
                return i
            }
        }
        return -1
    }

    /**
     * Extracts a structural summary of a candidate ARM64 function at [funcRva] for batch comparison
     * (`CompareCandidates` tool): entry validity, size until RET, stack frame size, FP saves,
     * accessed object field offsets, and BL/B callee RVAs.
     */
    data class FunctionStructuralSummary(
        val rva: Long,
        val entryKind: String,
        val sizeBytes: Int,
        val stackFrameBytes: Int,
        val fpSaves: Int,
        val fieldOffsets: List<Int>,
        val callees: List<Long>,
        val adaptiveAob: AdaptiveAobResult?
    )

    fun summarizeArm64Function(
        file: File,
        funcRva: Long,
        maxInstructions: Int = 96,
        segmentMap: ElfSegmentMap = parseSegmentMap(file)
    ): FunctionStructuralSummary? {
        if (!file.exists() || !file.isFile || funcRva <= 0x1000L) return null
        val bytes = readBytesAtRva(file, funcRva, maxInstructions * 4, segmentMap) ?: return null
        if (bytes.size < 4) return null

        val entryKind = when {
            isPlausibleArm64Prologue(bytes) -> "PROLOGUE"
            isPlausibleArm64FunctionEntry(file, funcRva, segmentMap) -> "LEAF"
            else -> "INVALID"
        }

        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val count = bytes.size / 4
        var actualIns = count
        var stackFrameBytes = 0
        val fieldOffsets = LinkedHashSet<Int>()
        val callees = LinkedHashSet<Long>()

        for (i in 0 until count) {
            val ins = bb.getInt(i * 4)
            if (i < 4 && stackFrameBytes == 0) {
                // SUB SP, SP, #imm12
                if ((ins and 0xFF8003FF.toInt()) == 0xD10003FF.toInt()) {
                    val shift12 = ((ins ushr 22) and 0x1) * 12
                    stackFrameBytes = ((ins ushr 10) and 0xFFF) shl shift12
                } else if ((ins and 0xFFC003E0.toInt()) == 0xA98003E0.toInt() && (ins and 0x00200000) != 0) {
                    // STP Xt1, Xt2, [SP, #-imm7]!
                    val imm7 = signExtend((ins ushr 15) and 0x7F, 7).toInt()
                    stackFrameBytes = kotlin.math.abs(imm7 * 8)
                }
            }
            decodeArm64UnsignedImmFieldOffset(ins)?.let { off ->
                if (off in 0x8..0x2000) fieldOffsets.add(off)
            }
            val op6 = (ins ushr 26) and 0x3F
            if (op6 == 0x25 || op6 == 0x05) {
                val pc = funcRva + i * 4L
                val imm26 = signExtend(ins and 0x03FFFFFF, 26)
                val target = pc + (imm26 shl 2)
                if (target > 0x1000L && target != funcRva) callees.add(target)
            }
            if (i > 0 && (ins == 0xD65F03C0.toInt() || ins == 0xD65F0FFF.toInt())) {
                actualIns = i + 1
                break
            }
        }

        val fpSaves = countPrologueFpSaves(file, funcRva, segmentMap)
        val adaptiveAob = if (entryKind != "INVALID") {
            generateAdaptiveUniqueArm64Aob(file, funcRva, segmentMap)
        } else null

        return FunctionStructuralSummary(
            rva = funcRva,
            entryKind = entryKind,
            sizeBytes = actualIns * 4,
            stackFrameBytes = stackFrameBytes,
            fpSaves = fpSaves,
            fieldOffsets = fieldOffsets.take(12),
            callees = callees.take(10),
            adaptiveAob = adaptiveAob
        )
    }

    // =========================================================================
    // STATIC UE4 / C++ ITANIUM ABI RTTI & VTABLE RESOLVER (BLR / BR Virtuals)
    // =========================================================================

    data class VtableResolutionResult(
        val className: String,
        val vtableBaseVaddr: Long,
        val slotOffset: Int,
        val targetFunctionRva: Long
    )

    /**
     * Inspects an ARM64 UE4 `exec*` thunk (or virtual wrapper) at [execRva] for a virtual dispatch
     * (`LDR Xm, [Xobj]; ... LDR Xn, [Xm, #vtableOff]; ... BLR/BR Xn`), ignoring `FFrame` (`X1`)
     * virtual calls. Returns the byte offset into the class vtable (multiple of 8), or `null`.
     */
    fun extractVirtualDispatchOffset(
        file: File,
        execRva: Long,
        segmentMap: ElfSegmentMap = parseSegmentMap(file)
    ): Int? {
        if (!file.exists() || !file.isFile || !segmentMap.is64Bit || execRva <= 0x10000L) return null
        val bytes = readBytesAtRva(file, execRva, 720, segmentMap) ?: return null
        if (bytes.size < 16) return null
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val insCount = bytes.size / 4

        val foundOffsets = mutableListOf<Int>()
        for (i in 0 until insCount) {
            val ins = bb.getInt(i * 4)
            if (i > 0 && (ins == 0xD65F03C0.toInt() || ins == 0xD65F0FFF.toInt())) break // RET / RETAA

            val isBlr = (ins and 0xFFFFFC1F.toInt()) == 0xD63F0000.toInt()
            val isBr = (ins and 0xFFFFFC1F.toInt()) == 0xD61F0000.toInt()
            if (!isBlr && !isBr) continue

            val callReg = (ins ushr 5) and 0x1F
            // Walk backwards up to 14 instructions to find `LDR XcallReg, [Xvtable, #vtableOff]`
            var vtableReg = -1
            var vtableOff = -1
            var ldrSlotIdx = -1
            val backStart = maxOf(0, i - 14)
            for (j in (i - 1) downTo backStart) {
                val pIns = bb.getInt(j * 4)
                // 64-bit unsigned-imm LDR Xt, [Xn, #pimm]: (ins & 0xFFC00000) == 0xF9400000
                if ((pIns and 0xFFC00000.toInt()) == 0xF9400000.toInt() && (pIns and 0x1F) == callReg) {
                    val imm12 = (pIns ushr 10) and 0xFFF
                    val rn = (pIns ushr 5) and 0x1F
                    if (rn != 31 && imm12 > 0) {
                        vtableReg = rn
                        vtableOff = imm12 * 8
                        ldrSlotIdx = j
                        break
                    }
                }
            }
            if (vtableOff <= 0 || vtableReg < 0) continue

            // Confirm `LDR Xvtable, [Xobj, #0]` within the preceding 16 instructions and reject `FFrame` (`X1`) calls
            var isFrameVirtualCall = false
            val vptrBackStart = maxOf(0, ldrSlotIdx - 16)
            for (j in (ldrSlotIdx - 1) downTo vptrBackStart) {
                val pIns = bb.getInt(j * 4)
                if ((pIns and 0xFFC00000.toInt()) == 0xF9400000.toInt() && (pIns and 0x1F) == vtableReg) {
                    val imm12 = (pIns ushr 10) and 0xFFF
                    val objReg = (pIns ushr 5) and 0x1F
                    if (imm12 == 0) {
                        if (objReg == 1) isFrameVirtualCall = true
                        break
                    }
                }
            }
            if (!isFrameVirtualCall) {
                foundOffsets.add(vtableOff)
            }
        }
        // In UE4 exec* thunks, the actual UObject virtual call happens AFTER StepCompiledIn/P_FINISH (last BLR/BR)
        return foundOffsets.lastOrNull()
    }

    /**
     * Locates the primary Itanium C++ ABI vtable (`_ZTV...` slot[0] vaddr) for [className] in a
     * stripped 64-bit ELF binary by following the RTTI pointer chain:
     * 1. Mangled typeinfo name string (`"<len><ClassName>\0"`, e.g. `"4AHUD\0"`) in non-exec segments
     * 2. `std::type_info` object (`_ZTI...`) whose `+0x08` pointer equals `nameVaddr`
     * 3. Primary vtable header (`offset_to_top == 0`, `typeinfo_ptr == typeinfoVaddr`, followed by
     *    executable function pointers in `PT_LOAD R-X`).
     */
    fun findItaniumVtableBase(
        file: File,
        className: String,
        segmentMap: ElfSegmentMap = parseSegmentMap(file)
    ): Long? {
        if (!file.exists() || !file.isFile || !segmentMap.is64Bit || className.length < 2) return null
        val dataSegments = segmentMap.readableSegments.filter { !it.isExecutable && it.fileSize >= 16L }
        val execSegments = segmentMap.executableSegments
        if (dataSegments.isEmpty() || execSegments.isEmpty()) return null

        val clean = className.substringAfterLast('.').substringAfterLast("::").trim()
        val candidateNames = linkedSetOf(clean).apply {
            if (!clean.startsWith("A") && !clean.startsWith("U") && !clean.startsWith("F")) {
                add("A$clean")
                add("U$clean")
                add("F$clean")
            }
        }

        for (name in candidateNames) {
            val mangledBytes = "${name.length}$name\u0000".toByteArray(Charsets.US_ASCII)
            val nameVaddrs = findExactByteSequenceVaddrs(file, mangledBytes, dataSegments, maxResults = 4)
            if (nameVaddrs.isEmpty()) continue

            for (nameVaddr in nameVaddrs) {
                // Step 2: Find _ZTI object where [zti + 8] == nameVaddr
                val namePtrHits = findAlignedPointerVaddrs(file, nameVaddr, dataSegments, maxResults = 4)
                for (namePtrVaddr in namePtrHits) {
                    val typeinfoVaddr = namePtrVaddr - 8L
                    if (typeinfoVaddr <= 0L) continue

                    // Step 3: Find _ZTV header where [ztv_hdr + 8] == typeinfoVaddr and [ztv_hdr + 0] == 0 (offset_to_top)
                    val tiPtrHits = findAlignedPointerVaddrs(file, typeinfoVaddr, dataSegments, maxResults = 6)
                    for (tiPtrVaddr in tiPtrHits) {
                        val headerBytes = readBytesAtVaddr(file, tiPtrVaddr - 8L, 48, segmentMap) ?: continue
                        if (headerBytes.size < 32) continue
                        val hbb = ByteBuffer.wrap(headerBytes).order(ByteOrder.LITTLE_ENDIAN)
                        val offsetToTop = hbb.getLong(0)
                        if (offsetToTop != 0L) continue

                        // Validate vtable slots[0..3]: at least 2 must point inside executable PT_LOAD segments
                        var execSlotCount = 0
                        val maxCheckSlots = minOf(4, (headerBytes.size - 16) / 8)
                        for (s in 0 until maxCheckSlots) {
                            val fnPtr = hbb.getLong(16 + s * 8)
                            if (execSegments.any { fnPtr >= it.vaddr && fnPtr < it.vaddr + it.fileSize }) {
                                execSlotCount++
                            }
                        }
                        if (execSlotCount >= 2 || (maxCheckSlots == 1 && execSlotCount == 1)) {
                            return tiPtrVaddr + 8L // vtableBase = address of slot[0]
                        }
                    }
                }
            }
        }
        return null
    }

    /**
     * End-to-end static resolution of a virtual UE4 `exec*` thunk (`BLR` / `BR` dispatch) to the
     * real overridden C++ virtual function RVA via Itanium RTTI vtable lookup.
     */
    fun resolveVirtualCallFromExecThunk(
        file: File,
        execRva: Long,
        classHints: Collection<String>,
        segmentMap: ElfSegmentMap = parseSegmentMap(file),
        vtableCache: MutableMap<String, Long>? = null
    ): VtableResolutionResult? {
        if (classHints.isEmpty()) return null
        val slotOffset = extractVirtualDispatchOffset(file, execRva, segmentMap) ?: return null
        val execSegments = segmentMap.executableSegments
        if (execSegments.isEmpty()) return null

        for (cls in classHints) {
            val cacheKey = cls.lowercase(Locale.US)
            val vtableBase = if (vtableCache != null) {
                val cached = vtableCache[cacheKey]
                if (cached != null) {
                    cached.takeIf { it > 0L }
                } else {
                    val found = findItaniumVtableBase(file, cls, segmentMap)
                    vtableCache[cacheKey] = found ?: -1L
                    found
                }
            } else {
                findItaniumVtableBase(file, cls, segmentMap)
            } ?: continue

            val slotBytes = readBytesAtVaddr(file, vtableBase + slotOffset.toLong(), 8, segmentMap) ?: continue
            if (slotBytes.size < 8) continue
            val targetRva = ByteBuffer.wrap(slotBytes).order(ByteOrder.LITTLE_ENDIAN).getLong(0)
            val inExec = execSegments.any { targetRva >= it.vaddr && targetRva < it.vaddr + it.fileSize }
            if (inExec && isPlausibleArm64FunctionEntry(file, targetRva, segmentMap)) {
                return VtableResolutionResult(
                    className = cls,
                    vtableBaseVaddr = vtableBase,
                    slotOffset = slotOffset,
                    targetFunctionRva = targetRva
                )
            }
        }
        return null
    }

    /**
     * Reads [length] bytes at any readable virtual address [vaddr] (including `.rodata`/`.data.rel.ro`).
     */
    fun readBytesAtVaddr(
        file: File,
        vaddr: Long,
        length: Int,
        segmentMap: ElfSegmentMap = parseSegmentMap(file)
    ): ByteArray? {
        if (!file.exists() || !file.isFile || vaddr < 0L || length <= 0) return null
        val fileOff = segmentMap.vaddrToFileOffset(vaddr) ?: return null
        return runCatching {
            RandomAccessFile(file, "r").use { raf ->
                if (fileOff < 0L || fileOff >= raf.length()) return@runCatching null
                val actualLen = minOf(length.toLong(), raf.length() - fileOff).toInt()
                if (actualLen <= 0) return@runCatching null
                val out = ByteArray(actualLen)
                raf.seek(fileOff)
                raf.readFully(out)
                out
            }
        }.getOrNull()
    }

    private fun findExactByteSequenceVaddrs(
        file: File,
        needle: ByteArray,
        segments: List<LoadSegment>,
        maxResults: Int
    ): List<Long> {
        if (needle.isEmpty()) return emptyList()
        val results = mutableListOf<Long>()
        val overlap = needle.size - 1
        val buffer = ByteArray(CHUNK_SIZE + overlap)
        val first = needle[0]
        runCatching {
            RandomAccessFile(file, "r").use { raf ->
                val fileLen = raf.length()
                for (seg in segments) {
                    if (results.size >= maxResults) break
                    val rangeEnd = minOf(seg.fileOffset + seg.fileSize, fileLen)
                    var filePos = seg.fileOffset
                    while (filePos < rangeEnd && results.size < maxResults) {
                        val toRead = minOf(buffer.size.toLong(), rangeEnd - filePos).toInt()
                        if (toRead < needle.size) break
                        raf.seek(filePos)
                        raf.readFully(buffer, 0, toRead)
                        val limit = toRead - needle.size
                        var i = 0
                        while (i <= limit && results.size < maxResults) {
                            if (buffer[i] == first) {
                                var ok = true
                                for (j in 1 until needle.size) {
                                    if (buffer[i + j] != needle[j]) {
                                        ok = false
                                        break
                                    }
                                }
                                if (ok) {
                                    // Ensure byte before mangled name is null/non-digit so "4AHUD" doesn't match "14AHUD"
                                    val prevIsDigit = i > 0 && buffer[i - 1].toInt() in '0'.code..'9'.code
                                    if (!prevIsDigit) {
                                        results.add(seg.vaddr + ((filePos + i) - seg.fileOffset))
                                    }
                                }
                            }
                            i++
                        }
                        if (filePos + toRead >= rangeEnd) break
                        filePos += CHUNK_SIZE
                    }
                }
            }
        }
        return results
    }

    private fun findAlignedPointerVaddrs(
        file: File,
        targetVaddr: Long,
        segments: List<LoadSegment>,
        maxResults: Int
    ): List<Long> {
        val results = mutableListOf<Long>()
        val buffer = ByteArray(CHUNK_SIZE)
        runCatching {
            RandomAccessFile(file, "r").use { raf ->
                val fileLen = raf.length()
                for (seg in segments) {
                    if (results.size >= maxResults) break
                    val rangeEnd = minOf(seg.fileOffset + seg.fileSize, fileLen)
                    var filePos = seg.fileOffset
                    while (filePos < rangeEnd && results.size < maxResults) {
                        val toRead = minOf(buffer.size.toLong(), rangeEnd - filePos).toInt()
                        if (toRead < 8) break
                        raf.seek(filePos)
                        raf.readFully(buffer, 0, toRead)
                        val bb = ByteBuffer.wrap(buffer, 0, toRead).order(ByteOrder.LITTLE_ENDIAN)
                        // Align start to 8 bytes relative to segment vaddr
                        val segOff = filePos - seg.fileOffset
                        val alignPad = ((8L - ((seg.vaddr + segOff) and 7L)) and 7L).toInt()
                        var i = alignPad
                        while (i + 8 <= toRead && results.size < maxResults) {
                            if (bb.getLong(i) == targetVaddr) {
                                results.add(seg.vaddr + segOff + i)
                            }
                            i += 8
                        }
                        if (filePos + toRead >= rangeEnd) break
                        filePos += (toRead - (toRead % 8)).coerceAtLeast(8)
                    }
                }
            }
        }
        return results
    }

    /**
     * Counts how many floating-point/SIMD callee-saved register stores (`STP D*, [SP, ...]` / `STR D*, [SP, ...]`)
     * appear in the first 8 instructions of [funcRva].
     * Zero-arg C++ virtuals (like `AHUD::DrawHUD()`) save 0 FP registers, whereas float-heavy drawing helpers
     * (like `AHUD::DrawTexture(8 floats)`) save 3-4 pairs (`D8..D15`).
     */
    fun countPrologueFpSaves(
        file: File,
        funcRva: Long,
        segmentMap: ElfSegmentMap = parseSegmentMap(file)
    ): Int {
        val bytes = readBytesAtRva(file, funcRva, 32, segmentMap) ?: return 0
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val count = bytes.size / 4
        var fpSaves = 0
        for (i in 0 until count) {
            val ins = bb.getInt(i * 4)
            // STP Dt1, Dt2, [SP, ...] (signed offset 0x6D000000 or pre-indexed 0x6D800000, Rn=31)
            val isStpD = ((ins and 0xFF4003E0.toInt()) == 0x6D0003E0.toInt())
            // STR Dt, [SP, ...] (pre-indexed 0xFC000FE0 or unsigned offset 0xFD0003E0)
            val isStrD = ((ins and 0xFFE00FE0.toInt()) == 0xFC000FE0.toInt()) ||
                ((ins and 0xFFC003E0.toInt()) == 0xFD0003E0.toInt())
            if (isStpD || isStrD) fpSaves++
        }
        return fpSaves
    }

    private fun findEnclosingFunctionStart(
        raf: RandomAccessFile,
        seg: LoadSegment,
        siteRva: Long,
        maxBackBytes: Int = 2048
    ): Long? {
        val searchStartRva = maxOf(seg.vaddr, (siteRva - maxBackBytes) and -4L)
        val byteLen = (siteRva - searchStartRva + 4L).toInt()
        if (byteLen < 4) return siteRva
        val fileOff = seg.fileOffset + (searchStartRva - seg.vaddr)
        val buf = ByteArray(byteLen)
        raf.seek(fileOff)
        raf.readFully(buf)
        val bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)
        val insCount = byteLen / 4

        // Walk backward from xref site to nearest function prologue
        for (i in (insCount - 1) downTo 0) {
            val ins = bb.getInt(i * 4)
            if (isStrongArm64Prologue(ins)) {
                // Check if preceded by PACIASP (0xD503233F) or BTI c (0xD503245F)
                val startIdx = if (i > 0 && isProloguePrefix(bb.getInt((i - 1) * 4))) i - 1 else i
                return searchStartRva + startIdx * 4L
            }
            // If we hit a RET / BRK / UDF before finding a prologue, the instruction right after it is likely the start
            if (i < insCount - 1 && isFunctionBoundaryPrev(ins)) {
                return searchStartRva + (i + 1) * 4L
            }
        }
        return null
    }

    private fun decodeAdrpTargetPage(pc: Long, ins: Int): Long {
        val immlo = (ins ushr 29) and 0x3
        val immhi = (ins ushr 5) and 0x7FFFF
        val imm21 = signExtend((immhi shl 2) or immlo, 21)
        return (pc and -4096L) + (imm21 shl 12)
    }

    private fun signExtend(value: Int, bits: Int): Long {
        val shift = 64 - bits
        return (value.toLong() shl shift) shr shift
    }

    private fun isProloguePrefix(ins: Int): Boolean {
        return ins == 0xD503233F.toInt() || // PACIASP
            ins == 0xD503245F.toInt() ||    // BTI c
            ins == 0xD50324DF.toInt()       // BTI jc
    }

    private fun isStrongArm64Prologue(ins: Int): Boolean {
        // SUB SP, SP, #imm (64-bit): bits[31:22] = 1101000100 (0xD1000000), Rn=31, Rd=31
        if ((ins and 0xFF8003FF.toInt()) == 0xD10003FF.toInt()) return true
        // STP Xt1, Xt2, [SP, #-imm]! (pre-indexed): bits[31:22] = 1010100110 (0xA9800000), Rn=31, negative imm7 (bit 21 = 1)
        if ((ins and 0xFFC003E0.toInt()) == 0xA98003E0.toInt() && (ins and 0x00200000) != 0) return true
        // STP Dt1, Dt2, [SP, #-imm]! (FP pre-indexed): 0x6D8003E0 with negative imm7
        if ((ins and 0xFFC003E0.toInt()) == 0x6D8003E0.toInt() && (ins and 0x00200000) != 0) return true
        // STP Qt1, Qt2, [SP, #-imm]! (128-bit SIMD pre-indexed): 0xAD8003E0 with negative imm7
        if ((ins and 0xFFC003E0.toInt()) == 0xAD8003E0.toInt() && (ins and 0x00200000) != 0) return true
        // STR Xt, [SP, #-imm]! (pre-indexed): 0xF8000FE0 with negative imm9
        if ((ins and 0xFFE00FE0.toInt()) == 0xF8000FE0.toInt() && (ins and 0x00100000) != 0) return true
        // STR Dt, [SP, #-imm]! (64-bit FP pre-indexed, e.g. AHUD::Project / AHUD::DrawText): 0xFC000FE0 with negative imm9
        if ((ins and 0xFFE00FE0.toInt()) == 0xFC000FE0.toInt() && (ins and 0x00100000) != 0) return true
        // STR Qt, [SP, #-imm]! (128-bit SIMD pre-indexed): 0x3C800FE0 with negative imm9
        if ((ins and 0xFFE00FE0.toInt()) == 0x3C800FE0.toInt() && (ins and 0x00100000) != 0) return true
        return false
    }

    private fun isArm64PrologueInstruction(ins: Int): Boolean {
        return isStrongArm64Prologue(ins) || isProloguePrefix(ins)
    }

    private fun isFunctionBoundaryPrev(ins: Int): Boolean {
        val op6 = (ins ushr 26) and 0x3F
        return ins == 0xD65F03C0.toInt() || // RET
            ins == 0xD65F0FFF.toInt() ||    // RETAA
            ins == 0xD503201F.toInt() ||    // NOP
            ins == 0x00000000 ||            // Zero padding
            op6 == 0x05 ||                  // B <tailcall>
            op6 == 0x25 ||                  // BL <noreturn> (e.g. Clang __stack_chk_fail)
            (ins and 0xFFE0001F.toInt()) == 0xD4200000.toInt() // BRK #imm
    }
}
