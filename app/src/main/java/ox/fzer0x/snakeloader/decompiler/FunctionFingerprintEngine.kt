package ox.fzer0x.snakeloader.decompiler

import ox.fzer0x.snakeloader.ai.StaticAobScanner
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/**
 * Compact, relocation-invariant structural fingerprint of a native ARM64 function (~250 bytes as JSON).
 *
 * Captured automatically during successful audits / snapshots and used as a lightweight Mini-BinDiff
 * engine after game updates to relocate stripped C++ functions even when their prologue bytes change
 * and no reflection or ELF symbols exist.
 */
data class FunctionFingerprint(
    val symbolName: String,
    val moduleName: String,
    val rva: Long,
    val sizeBytes: Int,
    val stackFrameBytes: Int,
    val fpSaves: Int,
    val callCount: Int,
    val branchCount: Int,
    val fieldOffsets: List<Int> = emptyList(),
    val instructionClassSeq: String = "",
    val referencedStrings: List<String> = emptyList(),
    val prologueAob: String? = null
)

data class FingerprintMatchResult(
    val candidateRva: Long,
    val score: Int,
    val reasons: List<String>,
    val candidateFingerprint: FunctionFingerprint
)

object FunctionFingerprintEngine {

    private const val MAX_SCAN_INSTRUCTIONS = 128
    private const val SEQ_MAX_LEN = 36

    /**
     * Extracts a structural [FunctionFingerprint] from [file] at runtime [rva].
     */
    fun extractFingerprint(
        file: File,
        rva: Long,
        symbolName: String,
        moduleName: String = file.name,
        segmentMap: ElfBinaryAnalyzer.ElfSegmentMap = ElfBinaryAnalyzer.parseSegmentMap(file)
    ): FunctionFingerprint? {
        if (!file.exists() || !file.isFile || !segmentMap.is64Bit || rva <= 0x1000L) return null
        val bytes = ElfBinaryAnalyzer.readBytesAtRva(file, rva, MAX_SCAN_INSTRUCTIONS * 4, segmentMap) ?: return null
        if (bytes.size < 8) return null

        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val totalIns = bytes.size / 4

        var actualIns = totalIns
        var stackFrameBytes = 0
        var callCount = 0
        var branchCount = 0
        val fieldOffsets = LinkedHashSet<Int>()
        val seqBuilder = StringBuilder(SEQ_MAX_LEN)
        val adrpPages = HashMap<Int, Long>()
        val referencedStrings = LinkedHashSet<String>()

        for (i in 0 until totalIns) {
            val ins = bb.getInt(i * 4)
            val pc = rva + i * 4L

            // Track stack frame size in prologue
            if (i < 4 && stackFrameBytes == 0) {
                if ((ins and 0xFF8003FF.toInt()) == 0xD10003FF.toInt()) {
                    val shift12 = ((ins ushr 22) and 0x1) * 12
                    stackFrameBytes = ((ins ushr 10) and 0xFFF) shl shift12
                } else if ((ins and 0xFFC003E0.toInt()) == 0xA98003E0.toInt() && (ins and 0x00200000) != 0) {
                    val imm7 = signExtend7((ins ushr 15) and 0x7F)
                    stackFrameBytes = abs(imm7 * 8)
                }
            }

            // Track ADRP + ADD pairs to harvest referenced ASCII strings from .rodata
            val isAdrp = (ins and 0x9F000000.toInt()) == 0x90000000.toInt()
            if (isAdrp) {
                val rd = ins and 0x1F
                val immlo = (ins ushr 29) and 0x3
                val immhi = (ins ushr 5) and 0x7FFFF
                val imm21 = signExtend21((immhi shl 2) or immlo)
                adrpPages[rd] = (pc and -4096L) + (imm21 shl 12)
            } else if ((ins and 0xFF800000.toInt()) == 0x91000000.toInt()) {
                // ADD Xd, Xn, #imm12
                val rn = (ins ushr 5) and 0x1F
                val rd = ins and 0x1F
                val basePage = adrpPages[rn]
                if (basePage != null && referencedStrings.size < 4) {
                    val shift12 = ((ins ushr 22) and 0x1) * 12
                    val imm12 = ((ins ushr 10) and 0xFFF) shl shift12
                    val strVaddr = basePage + imm12
                    readPrintableAsciiString(file, strVaddr, segmentMap)?.let { referencedStrings.add(it) }
                }
                adrpPages.remove(rd)
            }

            // Field offsets (8/16/32/64-bit unsigned-imm LDR/STR on non-SP registers)
            ElfBinaryAnalyzer.decodeArm64UnsignedImmFieldOffset(ins)?.let { off ->
                if (off in 0x8..0x2000 && fieldOffsets.size < 16) fieldOffsets.add(off)
            }

            // Calls & conditional branches
            val op6 = (ins ushr 26) and 0x3F
            val isBl = op6 == 0x25
            val isBlr = (ins and 0xFFFFFC1F.toInt()) == 0xD63F0000.toInt()
            val isCondBranch = ((ins ushr 24) and 0xFE) == 0x54 ||
                ((ins ushr 24) and 0x7E) == 0x34 ||
                ((ins ushr 24) and 0x7E) == 0x36
            if (isBl || isBlr) callCount++
            if (isCondBranch) branchCount++

            // Relocation-invariant instruction class sequence
            if (seqBuilder.length < SEQ_MAX_LEN) {
                seqBuilder.append(classifyArm64Instruction(ins))
            }

            if (i > 0 && (ins == 0xD65F03C0.toInt() || ins == 0xD65F0FFF.toInt())) {
                actualIns = i + 1
                break
            }
        }

        val fpSaves = ElfBinaryAnalyzer.countPrologueFpSaves(file, rva, segmentMap)
        val prologueAob = StaticAobScanner.generateArm64AobSignature(bytes, minOf(6, actualIns)).takeIf { it.isNotBlank() }

        return FunctionFingerprint(
            symbolName = symbolName,
            moduleName = moduleName,
            rva = rva,
            sizeBytes = actualIns * 4,
            stackFrameBytes = stackFrameBytes,
            fpSaves = fpSaves,
            callCount = callCount,
            branchCount = branchCount,
            fieldOffsets = fieldOffsets.toList(),
            instructionClassSeq = seqBuilder.toString(),
            referencedStrings = referencedStrings.toList(),
            prologueAob = prologueAob
        )
    }

    /**
     * Computes a weighted structural similarity score (`0..140`) between a baseline [oldFp]
     * and a candidate [newFp] from the updated binary.
     */
    fun scoreSimilarity(
        oldFp: FunctionFingerprint,
        newFp: FunctionFingerprint,
        estimatedRva: Long? = null
    ): Pair<Int, List<String>> {
        var score = 0
        val reasons = mutableListOf<String>()

        // 1. Referenced ASCII Strings overlap (strongest anchor: up to 40 pts)
        if (oldFp.referencedStrings.isNotEmpty() && newFp.referencedStrings.isNotEmpty()) {
            val oldSet = oldFp.referencedStrings.toSet()
            val newSet = newFp.referencedStrings.toSet()
            val shared = oldSet.intersect(newSet)
            if (shared.isNotEmpty()) {
                val pts = (40 * shared.size / maxOf(oldSet.size, newSet.size)).coerceIn(20, 40)
                score += pts
                reasons.add("strings=${shared.take(2).joinToString(",")}")
            }
        }

        // 2. Instruction-class bigram Jaccard similarity (up to 30 pts)
        if (oldFp.instructionClassSeq.length >= 4 && newFp.instructionClassSeq.length >= 4) {
            val sim = bigramJaccard(oldFp.instructionClassSeq, newFp.instructionClassSeq)
            val pts = (sim * 30.0).toInt()
            if (pts >= 10) {
                score += pts
                reasons.add("cfgSim=${(sim * 100).toInt()}%")
            }
        }

        // 3. Object field-offset set Jaccard (up to 25 pts)
        if (oldFp.fieldOffsets.isNotEmpty() && newFp.fieldOffsets.isNotEmpty()) {
            val oldF = oldFp.fieldOffsets.toSet()
            val newF = newFp.fieldOffsets.toSet()
            val inter = oldF.intersect(newF).size
            val union = oldF.union(newF).size
            if (inter > 0 && union > 0) {
                val pts = (25 * inter / union).coerceIn(8, 25)
                score += pts
                reasons.add("fields=$inter/$union")
            }
        }

        // 4. Stack frame & FP-save ABI match (up to 12 pts)
        if (oldFp.stackFrameBytes == newFp.stackFrameBytes && oldFp.stackFrameBytes > 0) {
            score += 7
            reasons.add("stack=0x${Integer.toHexString(oldFp.stackFrameBytes)}")
        } else if (oldFp.stackFrameBytes > 0 && newFp.stackFrameBytes > 0 &&
            abs(oldFp.stackFrameBytes - newFp.stackFrameBytes) <= 0x10
        ) {
            score += 4
        }
        if (oldFp.fpSaves == newFp.fpSaves) {
            score += 5
        }

        // 5. Function size ratio (up to 10 pts)
        if (oldFp.sizeBytes > 0 && newFp.sizeBytes > 0) {
            val ratio = minOf(oldFp.sizeBytes, newFp.sizeBytes).toDouble() / maxOf(oldFp.sizeBytes, newFp.sizeBytes).toDouble()
            if (ratio >= 0.85) {
                score += 10
                reasons.add("size=${newFp.sizeBytes}B")
            } else if (ratio >= 0.65) {
                score += 5
            }
        }

        // 6. Call & branch count proximity (up to 10 pts)
        val callDiff = abs(oldFp.callCount - newFp.callCount)
        val branchDiff = abs(oldFp.branchCount - newFp.branchCount)
        if (callDiff == 0 && oldFp.callCount > 0) score += 6 else if (callDiff <= 1) score += 3
        if (branchDiff == 0 && oldFp.branchCount > 0) score += 4 else if (branchDiff <= 1) score += 2

        // 7. Spatial anchor proximity bonus (up to 13 pts)
        if (estimatedRva != null && estimatedRva > 0x10000L) {
            val dist = abs(newFp.rva - estimatedRva)
            when {
                dist <= 0x1000L -> {
                    score += 13
                    reasons.add("nearAnchor<=4KB")
                }
                dist <= 0x4000L -> {
                    score += 8
                    reasons.add("nearAnchor<=16KB")
                }
                dist <= 0x8000L -> score += 4
            }
        }

        return score to reasons
    }

    /**
     * Scans candidate functions around [centerRva] inside [file] and ranks them by Mini-BinDiff
     * structural similarity against [oldFp].
     */
    fun findBestMatchesAroundAnchor(
        file: File,
        oldFp: FunctionFingerprint,
        centerRva: Long,
        windowBytes: Int = 0x4000,
        maxCandidates: Int = 180,
        segmentMap: ElfBinaryAnalyzer.ElfSegmentMap = ElfBinaryAnalyzer.parseSegmentMap(file)
    ): List<FingerprintMatchResult> {
        if (!file.exists() || !file.isFile || centerRva <= 0x10000L) return emptyList()
        val nearPrologues = ElfBinaryAnalyzer.scanProloguesAroundAnchor(
            file = file,
            centerRva = centerRva,
            windowBytes = windowBytes,
            maxResults = maxCandidates,
            segmentMap = segmentMap
        )
        if (nearPrologues.isEmpty()) return emptyList()

        val scored = mutableListOf<FingerprintMatchResult>()
        for (cand in nearPrologues) {
            val candFp = extractFingerprint(
                file = file,
                rva = cand.rva,
                symbolName = oldFp.symbolName,
                moduleName = file.name,
                segmentMap = segmentMap
            ) ?: continue
            val (score, reasons) = scoreSimilarity(oldFp, candFp, estimatedRva = centerRva)
            if (score >= 45) {
                scored.add(FingerprintMatchResult(cand.rva, score, reasons, candFp))
            }
        }
        return scored.sortedByDescending { it.score }
    }

    private fun classifyArm64Instruction(ins: Int): Char {
        if (ins == 0xD65F03C0.toInt() || ins == 0xD65F0FFF.toInt()) return 'R' // RET
        val op6 = (ins ushr 26) and 0x3F
        if (op6 == 0x25 || (ins and 0xFFFFFC1F.toInt()) == 0xD63F0000.toInt()) return 'C' // BL / BLR
        if (op6 == 0x05 || (ins and 0xFFFFFC1F.toInt()) == 0xD61F0000.toInt() ||
            ((ins ushr 24) and 0xFE) == 0x54 ||
            ((ins ushr 24) and 0x7E) == 0x34 ||
            ((ins ushr 24) and 0x7E) == 0x36
        ) return 'B' // Branches
        if ((ins and 0x1F000000) == 0x10000000) return 'A' // ADR / ADRP
        if ((ins and 0xFF8003FF.toInt()) == 0xD10003FF.toInt() ||
            ((ins and 0xFFC003E0.toInt()) == 0xA98003E0.toInt() && (ins and 0x00200000) != 0)
        ) return 'P' // Stack prologue
        if ((ins and 0x3B000000) == 0x39000000) {
            return if ((ins and 0x00400000) != 0) 'L' else 'S' // Unsigned-imm LDR vs STR
        }
        if (((ins ushr 25) and 0x7) == 0x7) return 'F' // FP / NEON
        if (((ins ushr 25) and 0x7) in listOf(0x4, 0x5)) return 'M' // Data processing (imm/reg)
        return 'O'
    }

    private fun bigramJaccard(a: String, b: String): Double {
        if (a.length < 2 || b.length < 2) return 0.0
        val setA = HashSet<String>(a.length)
        val setB = HashSet<String>(b.length)
        for (i in 0 until a.length - 1) setA.add(a.substring(i, i + 2))
        for (i in 0 until b.length - 1) setB.add(b.substring(i, i + 2))
        val inter = setA.intersect(setB).size
        val union = setA.union(setB).size
        return if (union == 0) 0.0 else inter.toDouble() / union.toDouble()
    }

    private fun readPrintableAsciiString(
        file: File,
        vaddr: Long,
        segmentMap: ElfBinaryAnalyzer.ElfSegmentMap
    ): String? {
        val raw = ElfBinaryAnalyzer.readBytesAtVaddr(file, vaddr, 48, segmentMap) ?: return null
        val sb = StringBuilder()
        for (b in raw) {
            val c = b.toInt() and 0xFF
            if (c == 0) break
            if (c !in 0x20..0x7E) return null
            sb.append(c.toChar())
        }
        return sb.toString().takeIf { it.length in 4..44 }
    }

    private fun signExtend7(value: Int): Int = (value shl 25) shr 25
    private fun signExtend21(value: Int): Long = (value.toLong() shl 43) shr 43
}
