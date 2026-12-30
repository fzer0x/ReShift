package ox.fzer0x.snakeloader.decompiler

import android.util.Log
import ox.fzer0x.snakeloader.data.TargetArchitecture
import java.util.Locale

/**
 * Supported native instruction set architectures for Capstone disassembly & Keystone assembly.
 * Numeric [id] values must stay identical to `asm-engine-bridge.cpp`.
 */
enum class AsmArch(
    val id: Int,
    val label: String,
    val alignmentBytes: Int
) {
    ARM64(0, "ARM64", 4),
    ARM32(1, "ARM32", 4),
    THUMB(2, "Thumb-2", 2),
    X86(3, "x86", 1),
    X86_64(4, "x86_64", 1);

    fun toTargetArchitecture(): TargetArchitecture = when (this) {
        ARM64 -> TargetArchitecture.ARM64
        ARM32 -> TargetArchitecture.ARM32
        THUMB -> TargetArchitecture.THUMB
        X86 -> TargetArchitecture.X86
        X86_64 -> TargetArchitecture.X86_64
    }

    companion object {
        fun fromTargetArchitecture(arch: TargetArchitecture): AsmArch = when (arch) {
            TargetArchitecture.ARM64 -> ARM64
            TargetArchitecture.ARM32 -> ARM32
            TargetArchitecture.THUMB -> THUMB
            TargetArchitecture.X86 -> X86
            TargetArchitecture.X86_64 -> X86_64
            TargetArchitecture.UNKNOWN -> ARM64
        }

        fun fromElfArchitecture(archString: String?, is64Bit: Boolean = true, address: Long = 0L): AsmArch {
            val lower = archString?.lowercase(Locale.US).orEmpty()
            return when {
                lower.contains("thumb") -> THUMB
                lower.contains("arm64") || lower.contains("aarch64") -> ARM64
                lower.contains("x86_64") || lower.contains("amd64") -> X86_64
                lower.contains("x86") || lower.contains("i386") || lower.contains("i686") -> X86
                lower.contains("arm") -> if ((address and 1L) == 1L) THUMB else ARM32
                is64Bit -> ARM64
                else -> if ((address and 1L) == 1L) THUMB else ARM32
            }
        }

        fun fromNameOrDefault(name: String?, default: AsmArch = ARM64): AsmArch {
            if (name.isNullOrBlank()) return default
            val normalized = name.trim().uppercase(Locale.US).replace("-", "_")
            return when (normalized) {
                "ARM64", "AARCH64", "ARM64_V8A" -> ARM64
                "ARM32", "ARM", "ARMEABI", "ARMEABI_V7A" -> ARM32
                "THUMB", "THUMB2", "THUMB_2" -> THUMB
                "X86", "I386", "I686" -> X86
                "X86_64", "X64", "AMD64" -> X86_64
                else -> entries.firstOrNull { it.name == normalized } ?: default
            }
        }
    }
}

data class AssembleResult(
    val success: Boolean,
    val bytes: ByteArray = ByteArray(0),
    val hexBytes: String = "",
    val spacedHex: String = "",
    val statementCount: Int = 0,
    val error: String? = null,
    val engineUsed: String = "Keystone"
)

/**
 * JNI bridge to `libreshift_asm.so` (Capstone 5.0.3 disassembler + Keystone 0.9.2 inline assembler).
 * Safely degrades to pure-Kotlin fallback when running in host JVM unit tests where Android NDK
 * shared libraries cannot be loaded.
 */
object NativeAsmEngine {
    private const val TAG = "NativeAsmEngine"

    @Volatile
    private var nativeLoaded: Boolean = false

    @Volatile
    private var loadAttempted: Boolean = false

    @Volatile
    private var cachedVersions: String = "Kotlin Fallback"

    private fun ensureLoaded(): Boolean {
        if (loadAttempted) return nativeLoaded
        synchronized(this) {
            if (loadAttempted) return nativeLoaded
            loadAttempted = true
            nativeLoaded = try {
                System.loadLibrary("reshift_asm")
                cachedVersions = runCatching { nativeGetEngineVersions() }.getOrDefault("Capstone + Keystone")
                Log.i(TAG, "Loaded libreshift_asm.so ($cachedVersions)")
                true
            } catch (t: Throwable) {
                // Expected in host JVM unit tests or unsupported environments
                cachedVersions = "Kotlin Fallback (Native unavailable)"
                false
            }
            return nativeLoaded
        }
    }

    val isNativeAvailable: Boolean
        get() = ensureLoaded()

    fun getEngineVersions(): String {
        ensureLoaded()
        return cachedVersions
    }

    /**
     * Disassembles [bytes] using Capstone for the specified [arch].
     * Returns `null` if native Capstone is unavailable (allowing caller fallback).
     */
    fun disassembleNative(
        bytes: ByteArray,
        baseAddress: Long,
        arch: AsmArch = AsmArch.ARM64,
        maxInstructions: Int = 128
    ): List<DisassemblyLine>? {
        if (bytes.isEmpty() || maxInstructions <= 0) return emptyList()
        if (!ensureLoaded()) return null

        val effectiveAddr = if (arch == AsmArch.THUMB) (baseAddress and -2L) else baseAddress
        val rawLines = runCatching {
            nativeDisassemble(bytes, effectiveAddr, arch.id, maxInstructions)
        }.getOrNull() ?: return null

        val result = ArrayList<DisassemblyLine>(rawLines.size)
        for (raw in rawLines) {
            val parts = raw.split('\t')
            if (parts.size < 4) continue
            val addrHex = parts[0]
            val bytesHex = parts[1]
            val mnemonic = parts[2].uppercase(Locale.US)
            val operands = parts[3]
            val isBranch = parts.getOrNull(4) == "1"
            val branchTarget = parts.getOrNull(5)?.takeIf { it.isNotBlank() }

            val comment = buildCapstoneComment(mnemonic, operands, branchTarget)
            result.add(
                DisassemblyLine(
                    addressHex = addrHex,
                    bytesHex = bytesHex,
                    mnemonic = mnemonic,
                    operands = operands,
                    comment = comment,
                    isBranchTarget = isBranch,
                    branchTargetAddress = branchTarget
                )
            )
        }
        return result
    }

    /**
     * Assembles inline assembly instructions (newline or `;`-separated) into machine code bytes
     * via Keystone NDK engine (with a compact ARM64 fallback for JVM unit tests).
     */
    fun assemble(
        assembly: String,
        baseAddress: Long = 0L,
        arch: AsmArch = AsmArch.ARM64
    ): AssembleResult {
        val cleaned = normalizeAssemblyInput(assembly)
        if (cleaned.isEmpty()) {
            return AssembleResult(success = false, error = "Assembly input is empty")
        }

        if (ensureLoaded()) {
            val effectiveAddr = if (arch == AsmArch.THUMB) (baseAddress and -2L) else baseAddress
            val raw = runCatching { nativeAssemble(cleaned, effectiveAddr, arch.id) }.getOrNull()
            if (raw != null && raw.size >= 3) {
                val status = raw[0]
                val payload = raw[1]
                val count = raw[2].toIntOrNull() ?: 0
                if (status == "OK") {
                    if (payload.isEmpty()) {
                        return AssembleResult(
                            success = false,
                            error = "Assembler produced 0 bytes for input"
                        )
                    }
                    val bytes = hexToBytes(payload)
                    return AssembleResult(
                        success = true,
                        bytes = bytes,
                        hexBytes = payload.uppercase(Locale.US),
                        spacedHex = formatSpacedHex(bytes),
                        statementCount = count,
                        engineUsed = "Keystone"
                    )
                }
                return AssembleResult(
                    success = false,
                    error = "Keystone (${arch.label}): $payload",
                    statementCount = count,
                    engineUsed = "Keystone"
                )
            }
        }

        // Pure-Kotlin fallback for common ARM64/ARM32/Thumb/x86_64 instructions (used in JVM tests)
        return assembleFallback(cleaned, arch)
    }

    /**
     * Normalizes comments (`//`, `#` full-line, `/* */`) and multi-line assembly into `;`-delimited
     * statements compatible with Keystone.
     */
    internal fun normalizeAssemblyInput(raw: String): String {
        val withoutBlockComments = raw.replace(Regex("/\\*[\\s\\S]*?\\*/"), " ")
        return withoutBlockComments
            .lines()
            .map { line ->
                // Strip C/C++ style `//` comments; preserve `#imm` operands
                val noSlashComment = line.substringBefore("//").trim()
                if (noSlashComment.startsWith("#") || noSlashComment.startsWith("@")) "" else noSlashComment
            }
            .filter { it.isNotBlank() }
            .joinToString("; ")
    }

    private fun buildCapstoneComment(mnemonic: String, operands: String, branchTarget: String?): String? {
        return when {
            mnemonic == "RET" || mnemonic == "RETA" || mnemonic == "RETAA" || mnemonic == "RETAB" ||
                (mnemonic == "BX" && operands.equals("lr", ignoreCase = true)) -> "// Function Return"
            mnemonic == "BL" || mnemonic == "CALL" -> branchTarget?.let { "// Call $it" }
            mnemonic == "BLR" || mnemonic == "BLX" -> "// Indirect call ($operands)"
            mnemonic == "SVC" || mnemonic == "SYSCALL" -> "// System Call ($operands)"
            mnemonic == "ADRP" -> "// PC-relative page address"
            branchTarget != null -> "// Branch -> $branchTarget"
            else -> null
        }
    }

    private fun assembleFallback(normalized: String, arch: AsmArch): AssembleResult {
        val statements = normalized.split(';').map { it.trim() }.filter { it.isNotBlank() }
        if (statements.isEmpty()) {
            return AssembleResult(success = false, error = "Assembly input is empty", engineUsed = "Fallback")
        }

        val out = ArrayList<Byte>()
        for (stmt in statements) {
            val encoded = encodeFallbackInstruction(stmt, arch)
                ?: return AssembleResult(
                    success = false,
                    error = "Native Keystone engine unavailable; fallback cannot encode '$stmt' for ${arch.label}",
                    engineUsed = "Fallback"
                )
            for (b in encoded) out.add(b)
        }

        val bytes = out.toByteArray()
        return AssembleResult(
            success = true,
            bytes = bytes,
            hexBytes = bytes.joinToString("") { String.format(Locale.US, "%02X", it.toInt() and 0xFF) },
            spacedHex = formatSpacedHex(bytes),
            statementCount = statements.size,
            engineUsed = "Fallback"
        )
    }

    private fun encodeFallbackInstruction(stmt: String, arch: AsmArch): ByteArray? {
        val s = stmt.trim().replace(Regex("\\s+"), " ").lowercase(Locale.US)
        return when (arch) {
            AsmArch.ARM64 -> encodeArm64Fallback(s)
            AsmArch.ARM32 -> when (s) {
                "nop" -> byteArrayOf(0x00, 0xF0.toByte(), 0x20, 0xE3.toByte())
                "bx lr" -> byteArrayOf(0x1E, 0xFF.toByte(), 0x2F, 0xE1.toByte())
                "mov r0, #0" -> byteArrayOf(0x00, 0x00, 0xA0.toByte(), 0xE3.toByte())
                "mov r0, #1" -> byteArrayOf(0x01, 0x00, 0xA0.toByte(), 0xE3.toByte())
                else -> null
            }
            AsmArch.THUMB -> when (s) {
                "nop" -> byteArrayOf(0x00, 0xBF.toByte())
                "bx lr" -> byteArrayOf(0x70, 0x47)
                "movs r0, #0", "mov r0, #0" -> byteArrayOf(0x00, 0x20)
                "movs r0, #1", "mov r0, #1" -> byteArrayOf(0x01, 0x20)
                else -> null
            }
            AsmArch.X86, AsmArch.X86_64 -> when (s) {
                "nop" -> byteArrayOf(0x90.toByte())
                "ret" -> byteArrayOf(0xC3.toByte())
                "xor eax, eax" -> byteArrayOf(0x31, 0xC0.toByte())
                else -> null
            }
        }
    }

    private fun encodeArm64Fallback(s: String): ByteArray? {
        if (s == "nop") return int32ToLeBytes(0xD503201F.toInt())
        if (s == "ret") return int32ToLeBytes(0xD65F03C0.toInt())

        // MOV Wd/Xd, #imm16  (MOVZ encoding: sf 10 100101 00 imm16 Rd)
        val movImm = Regex("^movz?\\s+([wx])(\\d{1,2})\\s*,\\s*#?(0x[0-9a-f]+|\\d+)$").matchEntire(s)
        if (movImm != null) {
            val is64 = movImm.groupValues[1] == "x"
            val reg = movImm.groupValues[2].toIntOrNull() ?: return null
            if (reg !in 0..30) return null
            val immToken = movImm.groupValues[3]
            val imm = if (immToken.startsWith("0x")) {
                immToken.removePrefix("0x").toIntOrNull(16)
            } else {
                immToken.toIntOrNull()
            } ?: return null
            if (imm !in 0..0xFFFF) return null
            val base = if (is64) 0xD2800000.toInt() else 0x52800000
            val ins = base or ((imm and 0xFFFF) shl 5) or (reg and 0x1F)
            return int32ToLeBytes(ins)
        }
        return null
    }

    private fun int32ToLeBytes(v: Int): ByteArray = byteArrayOf(
        (v and 0xFF).toByte(),
        ((v ushr 8) and 0xFF).toByte(),
        ((v ushr 16) and 0xFF).toByte(),
        ((v ushr 24) and 0xFF).toByte()
    )

    private fun hexToBytes(hex: String): ByteArray {
        val clean = hex.replace(Regex("\\s+"), "")
        return ByteArray(clean.length / 2) { i ->
            clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }

    private fun formatSpacedHex(bytes: ByteArray): String =
        bytes.joinToString(" ") { String.format(Locale.US, "%02X", it.toInt() and 0xFF) }

    @JvmStatic
    private external fun nativeGetEngineVersions(): String

    @JvmStatic
    private external fun nativeDisassemble(
        code: ByteArray,
        baseAddress: Long,
        archId: Int,
        maxInstructions: Int
    ): Array<String>?

    @JvmStatic
    private external fun nativeAssemble(
        assembly: String,
        baseAddress: Long,
        archId: Int
    ): Array<String>?
}
