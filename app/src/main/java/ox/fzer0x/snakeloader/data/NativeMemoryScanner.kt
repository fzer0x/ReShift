package ox.fzer0x.snakeloader.data

import android.content.Context
import android.os.Build
import android.util.Log
import com.google.gson.JsonParser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ox.fzer0x.snakeloader.utils.ShellExecutor
import java.io.File
import java.util.Locale
import java.util.zip.ZipFile

enum class ScanValueType(val cliKey: String, val label: String) {
    I32("i32", "Int32 (Dword)"),
    I64("i64", "Int64 (Qword)"),
    F32("f32", "Float"),
    F64("f64", "Double"),
    I16("i16", "Int16 (Word)"),
    I8("i8", "Int8 (Byte)"),
    XOR32("xor32", "XOR-32 (Encrypted)")
}

enum class ScanMode(val cliKey: String, val label: String, val isFirstScanAllowed: Boolean, val needsValue: Boolean) {
    EXACT("exact", "Exact", true, true),
    RANGE("range", "Range", true, true),
    UNKNOWN("unknown", "Unknown Initial", true, false),
    CHANGED("changed", "Changed", false, false),
    UNCHANGED("unchanged", "Unchanged", false, false),
    INCREASED("increased", "Increased", false, false),
    DECREASED("decreased", "Decreased", false, false)
}

enum class ScanRegion(val cliKey: String, val label: String) {
    ANON("anon", "Anonymous / Alloc"),
    HEAP("heap", "Heap / Scudo"),
    DATA("data", ".so Data / BSS"),
    ALL_RW("all", "All RW-P")
}

data class MemoryScanHit(
    val addressHex: String,
    val value: String,
    val previousValue: String,
    val region: String,
    val valueType: ScanValueType = ScanValueType.I32,
    val isFrozen: Boolean = false
)

data class MemoryScanResponse(
    val ok: Boolean,
    val totalCount: Long = 0L,
    val scannedBytes: Long = 0L,
    val regionCount: Int = 0,
    val truncated: Boolean = false,
    val hits: List<MemoryScanHit> = emptyList(),
    val error: String? = null
)

data class PointerChainResult(
    val moduleName: String,
    val baseRvaHex: String,
    val offsetsHex: List<String>
) {
    fun formatChain(): String {
        val tail = offsetsHex.joinToString(" -> ") { "+$it" }
        return if (tail.isNotEmpty()) "$moduleName + $baseRvaHex -> $tail" else "$moduleName + $baseRvaHex"
    }

    fun toFridaSnippet(valueType: ScanValueType = ScanValueType.I32): String {
        val readCall = when (valueType) {
            ScanValueType.I8 -> "readS8()"
            ScanValueType.I16 -> "readS16()"
            ScanValueType.I32, ScanValueType.XOR32 -> "readS32()"
            ScanValueType.I64 -> "readS64()"
            ScanValueType.F32 -> "readFloat()"
            ScanValueType.F64 -> "readDouble()"
        }
        val steps = StringBuilder()
        steps.appendLine("const mod = Process.getModuleByName(\"$moduleName\");")
        steps.appendLine("let p = mod.base.add(ptr(\"$baseRvaHex\"));")
        offsetsHex.forEachIndexed { idx, off ->
            val isLast = idx == offsetsHex.lastIndex
            if (!isLast) {
                steps.appendLine("p = p.readPointer().add(ptr(\"$off\"));")
            } else {
                steps.appendLine("const targetAddr = p.readPointer().add(ptr(\"$off\"));")
            }
        }
        if (offsetsHex.isEmpty()) {
            steps.appendLine("const targetAddr = p;")
        }
        steps.appendLine("console.log(\"Resolved target @\", targetAddr, \"value =\", targetAddr.$readCall);")
        return steps.toString().trim()
    }
}

data class PointerScanResponse(
    val ok: Boolean,
    val indexedPointers: Long = 0L,
    val chains: List<PointerChainResult> = emptyList(),
    val error: String? = null
)

data class FrozenMemoryEntry(
    val pid: Int,
    val addressHex: String,
    val valueType: ScanValueType,
    val value: String
)

/**
 * High-speed root memory scanner & multi-level pointer-chain finder powered by the native
 * `libreshift_memscan.so` (`process_vm_readv`/`process_vm_writev`) helper binary.
 * Operates completely outside the target process (zero Frida injection required).
 */
class NativeMemoryScanner(private val context: Context) {

    companion object {
        private const val TAG = "NativeMemoryScanner"
        private const val REMOTE_BIN_PATH = "/data/adb/reshift/.memscan"
        private const val SESSION_FILE_PATH = "/data/adb/reshift/.memscan_session.bin"
        private const val BINARY_LIB_NAME = "libreshift_memscan.so"

        internal fun parseScanResponse(jsonRaw: String, valueType: ScanValueType): MemoryScanResponse {
            return runCatching {
                val jsonLine = extractJsonLine(jsonRaw)
                    ?: return MemoryScanResponse(ok = false, error = "Empty scanner output")
                val obj = JsonParser.parseString(jsonLine).asJsonObject
                val ok = obj.get("ok")?.asBoolean ?: false
                if (!ok) {
                    return MemoryScanResponse(ok = false, error = obj.get("error")?.asString ?: "Scan failed")
                }
                val total = obj.get("totalCount")?.asLong ?: 0L
                val scanned = obj.get("scannedBytes")?.asLong ?: 0L
                val regionCount = obj.get("regionCount")?.asInt ?: 0
                val truncated = obj.get("truncated")?.asBoolean ?: false
                val arr = obj.getAsJsonArray("results")
                val hits = mutableListOf<MemoryScanHit>()
                if (arr != null) {
                    for (el in arr) {
                        val item = el.asJsonObject
                        hits.add(
                            MemoryScanHit(
                                addressHex = item.get("addr")?.asString ?: continue,
                                value = item.get("value")?.asString ?: "",
                                previousValue = item.get("prev")?.asString ?: "",
                                region = item.get("region")?.asString ?: "[anon]",
                                valueType = valueType
                            )
                        )
                    }
                }
                MemoryScanResponse(
                    ok = true,
                    totalCount = total,
                    scannedBytes = scanned,
                    regionCount = regionCount,
                    truncated = truncated,
                    hits = hits
                )
            }.getOrElse { e ->
                MemoryScanResponse(ok = false, error = "Parse error: ${e.message}")
            }
        }

        internal fun parsePointerScanResponse(jsonRaw: String): PointerScanResponse {
            return runCatching {
                val jsonLine = extractJsonLine(jsonRaw)
                    ?: return PointerScanResponse(ok = false, error = "Empty pointer scan output")
                val obj = JsonParser.parseString(jsonLine).asJsonObject
                val ok = obj.get("ok")?.asBoolean ?: false
                if (!ok) {
                    return PointerScanResponse(ok = false, error = obj.get("error")?.asString ?: "Pointer scan failed")
                }
                val indexed = obj.get("indexedPointers")?.asLong ?: 0L
                val arr = obj.getAsJsonArray("chains")
                val chains = mutableListOf<PointerChainResult>()
                if (arr != null) {
                    for (el in arr) {
                        val item = el.asJsonObject
                        val mod = item.get("module")?.asString ?: continue
                        val baseRva = item.get("baseRva")?.asString ?: "0x0"
                        val offsets = mutableListOf<String>()
                        item.getAsJsonArray("offsets")?.forEach { o ->
                            offsets.add(o.asString)
                        }
                        chains.add(PointerChainResult(mod, baseRva, offsets))
                    }
                }
                PointerScanResponse(ok = true, indexedPointers = indexed, chains = chains)
            }.getOrElse { e ->
                PointerScanResponse(ok = false, error = "Parse error: ${e.message}")
            }
        }

        private fun extractJsonLine(raw: String): String? {
            return raw.lines()
                .map { it.trim() }
                .lastOrNull { it.startsWith("{") && it.endsWith("}") }
        }
    }

    private val freezeScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var freezeJob: Job? = null

    private val _frozenEntries = MutableStateFlow<Map<String, FrozenMemoryEntry>>(emptyMap())
    val frozenEntries: StateFlow<Map<String, FrozenMemoryEntry>> = _frozenEntries.asStateFlow()

    @Volatile
    private var resolvedBinPath: String? = null

    private fun ensureBinaryReady(): String? {
        resolvedBinPath?.let { existing ->
            val check = ShellExecutor.executeSimple("[ -x '$existing' ] && echo OK", useRoot = true).trim()
            if (check == "OK") return existing
        }

        // 1. Check extracted nativeLibraryDir first
        val nativeDir = context.applicationInfo.nativeLibraryDir
        if (!nativeDir.isNullOrBlank()) {
            val direct = File(nativeDir, BINARY_LIB_NAME)
            if (direct.exists() && direct.canExecute()) {
                resolvedBinPath = direct.absolutePath
                return resolvedBinPath
            }
        }

        // 2. Extract from Base/Split APK into cache and stage into root-only /data/adb/reshift/.memscan
        val apkPaths = buildList {
            context.applicationInfo.sourceDir?.let { add(it) }
            context.applicationInfo.splitSourceDirs?.let { addAll(it) }
        }
        val abis = Build.SUPPORTED_ABIS.toList().ifEmpty { listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86") }
        val tmpOut = File(context.cacheDir, "memscan_bin")

        var extracted = false
        outer@ for (apkPath in apkPaths) {
            val apkFile = File(apkPath)
            if (!apkFile.exists()) continue
            runCatching {
                ZipFile(apkFile).use { zip ->
                    for (abi in abis) {
                        val entry = zip.getEntry("lib/$abi/$BINARY_LIB_NAME") ?: continue
                        zip.getInputStream(entry).use { input ->
                            tmpOut.outputStream().use { output -> input.copyTo(output) }
                        }
                        extracted = true
                        break@outer
                    }
                }
            }
        }

        if (!extracted || !tmpOut.exists()) {
            Log.e(TAG, "Failed to locate $BINARY_LIB_NAME in APK for ABIs: $abis")
            return null
        }

        val stageCmd = "mkdir -p /data/adb/reshift && chmod 700 /data/adb/reshift && " +
            "cp -f '${tmpOut.absolutePath}' '$REMOTE_BIN_PATH' && " +
            "chmod 700 '$REMOTE_BIN_PATH' && restorecon '$REMOTE_BIN_PATH' 2>/dev/null || true"
        ShellExecutor.execute(stageCmd, useRoot = true)
        tmpOut.delete()

        val verify = ShellExecutor.executeSimple("[ -x '$REMOTE_BIN_PATH' ] && echo OK", useRoot = true).trim()
        if (verify == "OK") {
            resolvedBinPath = REMOTE_BIN_PATH
            return REMOTE_BIN_PATH
        }
        return null
    }

    suspend fun firstScan(
        pid: Int,
        valueType: ScanValueType,
        mode: ScanMode,
        value: String,
        valueMax: String = "",
        region: ScanRegion = ScanRegion.ANON,
        limit: Int = 200
    ): MemoryScanResponse = withContext(Dispatchers.IO) {
        val bin = ensureBinaryReady()
            ?: return@withContext MemoryScanResponse(ok = false, error = "Native memscan binary unavailable (root required)")

        val cmd = buildString {
            append("'$bin' scan --pid $pid --type ${valueType.cliKey} --mode ${mode.cliKey} ")
            append("--region ${region.cliKey} --session '$SESSION_FILE_PATH' --limit $limit")
            if (mode.needsValue && value.isNotBlank()) {
                append(" --val '${sanitizeNumericArg(value)}'")
            }
            if (mode == ScanMode.RANGE && valueMax.isNotBlank()) {
                append(" --val2 '${sanitizeNumericArg(valueMax)}'")
            }
        }

        val result = ShellExecutor.execute(cmd, useRoot = true)
        parseScanResponse(result.stdout.ifBlank { result.stderr }, valueType)
    }

    suspend fun refineScan(
        pid: Int,
        valueType: ScanValueType,
        mode: ScanMode,
        value: String = "",
        valueMax: String = "",
        limit: Int = 200
    ): MemoryScanResponse = withContext(Dispatchers.IO) {
        val bin = ensureBinaryReady()
            ?: return@withContext MemoryScanResponse(ok = false, error = "Native memscan binary unavailable")

        val cmd = buildString {
            append("'$bin' refine --pid $pid --mode ${mode.cliKey} --session '$SESSION_FILE_PATH' --limit $limit")
            if (mode.needsValue && value.isNotBlank()) {
                append(" --val '${sanitizeNumericArg(value)}'")
            }
            if (mode == ScanMode.RANGE && valueMax.isNotBlank()) {
                append(" --val2 '${sanitizeNumericArg(valueMax)}'")
            }
        }

        val result = ShellExecutor.execute(cmd, useRoot = true)
        parseScanResponse(result.stdout.ifBlank { result.stderr }, valueType)
    }

    suspend fun writeValue(
        pid: Int,
        addressHex: String,
        valueType: ScanValueType,
        value: String
    ): Result<String> = withContext(Dispatchers.IO) {
        val bin = ensureBinaryReady()
            ?: return@withContext Result.failure(IllegalStateException("Native memscan binary unavailable"))
        val safeAddr = sanitizeHexArg(addressHex)
        val safeVal = sanitizeNumericArg(value)
        val cmd = "'$bin' write --pid $pid --type ${valueType.cliKey} --addr '$safeAddr' --val '$safeVal'"
        val result = ShellExecutor.execute(cmd, useRoot = true)
        val out = result.stdout.trim()
        runCatching {
            val obj = JsonParser.parseString(out.lines().last { it.trim().startsWith("{") }).asJsonObject
            if (obj.get("ok")?.asBoolean == true) {
                obj.get("value")?.asString ?: safeVal
            } else {
                throw IllegalStateException(obj.get("error")?.asString ?: "Write failed")
            }
        }
    }

    suspend fun pointerScan(
        pid: Int,
        targetAddressHex: String,
        depth: Int = 2,
        maxOffsetHex: String = "0x1000",
        maxResults: Int = 60,
        moduleFilter: String = ""
    ): PointerScanResponse = withContext(Dispatchers.IO) {
        val bin = ensureBinaryReady()
            ?: return@withContext PointerScanResponse(ok = false, error = "Native memscan binary unavailable")
        val safeTarget = sanitizeHexArg(targetAddressHex)
        val safeMaxOff = sanitizeHexArg(maxOffsetHex.ifBlank { "0x1000" })
        val cmd = buildString {
            append("'$bin' ptrscan --pid $pid --target '$safeTarget' --depth ${depth.coerceIn(1, 3)} ")
            append("--max-offset '$safeMaxOff' --max-results ${maxResults.coerceIn(1, 200)}")
            val cleanMod = moduleFilter.trim().replace(Regex("[^A-Za-z0-9._-]"), "")
            if (cleanMod.isNotEmpty()) {
                append(" --module '$cleanMod'")
            }
        }

        val result = ShellExecutor.execute(cmd, useRoot = true)
        parsePointerScanResponse(result.stdout.ifBlank { result.stderr })
    }

    fun toggleFreeze(pid: Int, addressHex: String, valueType: ScanValueType, value: String): Boolean {
        val key = addressHex.lowercase(Locale.US)
        val current = _frozenEntries.value.toMutableMap()
        val nowFrozen = if (current.containsKey(key)) {
            current.remove(key)
            false
        } else {
            current[key] = FrozenMemoryEntry(pid, addressHex, valueType, value)
            true
        }
        _frozenEntries.value = current.toMap()
        syncFreezeLoop()
        return nowFrozen
    }

    fun clearAllFreezes() {
        _frozenEntries.value = emptyMap()
        freezeJob?.cancel()
        freezeJob = null
    }

    fun clearSession() {
        clearAllFreezes()
        ShellExecutor.execute("rm -f '$SESSION_FILE_PATH'", useRoot = true)
    }

    private fun syncFreezeLoop() {
        if (_frozenEntries.value.isEmpty()) {
            freezeJob?.cancel()
            freezeJob = null
            return
        }
        if (freezeJob?.isActive == true) return
        freezeJob = freezeScope.launch {
            while (isActive) {
                val snapshot = _frozenEntries.value.values.toList()
                if (snapshot.isEmpty()) break
                for (entry in snapshot) {
                    writeValue(entry.pid, entry.addressHex, entry.valueType, entry.value)
                }
                delay(180)
            }
        }
    }

    private fun sanitizeNumericArg(raw: String): String =
        raw.trim().replace(Regex("[^0-9A-Fa-fxX.+-]"), "")

    private fun sanitizeHexArg(raw: String): String {
        val clean = raw.trim().replace(Regex("[^0-9A-Fa-fxX]"), "")
        return if (clean.startsWith("0x", ignoreCase = true)) clean else "0x$clean"
    }
}
