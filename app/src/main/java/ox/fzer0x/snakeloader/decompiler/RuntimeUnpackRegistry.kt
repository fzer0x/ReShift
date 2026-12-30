package ox.fzer0x.snakeloader.decompiler

import android.content.Context
import android.util.Log
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import ox.fzer0x.snakeloader.utils.InputValidator
import ox.fzer0x.snakeloader.utils.ShellExecutor
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

/**
 * Runtime mapping captured from ART `JNIEnv->RegisterNatives`.
 * Connects Java native methods directly to stripped `.so` library + RVA offsets.
 */
data class JniNativeMapping(
    val packageName: String,
    val className: String,
    val methodName: String,
    val signature: String,
    val moduleName: String,
    val rvaHex: String,
    val fnPtrHex: String = "",
    val symbolName: String = "",
    val timestamp: Long = System.currentTimeMillis()
) {
    val normalizedClassName: String
        get() = normalizeJavaClassName(className)

    val shortClassName: String
        get() = normalizedClassName.substringAfterLast('.')

    val uniqueKey: String
        get() = "${packageName}|${normalizedClassName}#${methodName}${signature}@${moduleName}+${rvaHex.lowercase(Locale.US)}"

    fun formatXrefTag(): String = "jni: $moduleName+$rvaHex"

    companion object {
        fun normalizeJavaClassName(raw: String): String {
            var s = raw.trim()
            if (s.startsWith("L") && s.endsWith(";") && s.length > 2) {
                s = s.substring(1, s.length - 1)
            }
            return s.replace('/', '.')
        }
    }
}

/**
 * Metadata record for a DEX/CDEX file unpacked from live process memory at runtime.
 */
data class UnpackedDexArtifact(
    val packageName: String,
    val fileName: String,
    val remotePath: String,
    val localPath: String? = null,
    val sizeBytes: Long,
    val magic: String = "dex 039",
    val source: String = "Runtime",
    val classCount: Int = 0,
    val baseAddress: String = "",
    val timestamp: Long = System.currentTimeMillis()
) {
    val uniqueKey: String
        get() = "${packageName}|${fileName}|${sizeBytes}"

    val formattedSize: String
        get() = when {
            sizeBytes >= 1024 * 1024 -> String.format(Locale.US, "%.2f MB", sizeBytes.toDouble() / (1024.0 * 1024.0))
            sizeBytes >= 1024 -> String.format(Locale.US, "%.1f KB", sizeBytes.toDouble() / 1024.0)
            else -> "$sizeBytes B"
        }
}

/**
 * Process-wide reactive registry for live JNI `RegisterNatives` mappings and runtime-unpacked DEX files.
 * Populated in real time via [ox.fzer0x.snakeloader.utils.JsonMessageProcessor] and persisted per package.
 */
object RuntimeUnpackRegistry {
    private const val TAG = "RuntimeUnpackRegistry"
    private const val MAX_JNI_MAPPINGS = 2000
    private const val MAX_DEX_ARTIFACTS = 250

    private val lock = Any()
    private val gson = Gson()

    private val _jniMappings = MutableStateFlow<List<JniNativeMapping>>(emptyList())
    val jniMappings: StateFlow<List<JniNativeMapping>> = _jniMappings.asStateFlow()

    private val _unpackedDexFiles = MutableStateFlow<List<UnpackedDexArtifact>>(emptyList())
    val unpackedDexFiles: StateFlow<List<UnpackedDexArtifact>> = _unpackedDexFiles.asStateFlow()

    fun recordJniMapping(mapping: JniNativeMapping): Boolean {
        synchronized(lock) {
            val current = _jniMappings.value
            if (current.any { it.uniqueKey == mapping.uniqueKey }) {
                return false
            }
            val updated = (listOf(mapping) + current).take(MAX_JNI_MAPPINGS)
            _jniMappings.value = updated
            return true
        }
    }

    fun recordUnpackedDex(artifact: UnpackedDexArtifact): Boolean {
        synchronized(lock) {
            val current = _unpackedDexFiles.value.toMutableList()
            val existingIdx = current.indexOfFirst { it.uniqueKey == artifact.uniqueKey }
            if (existingIdx >= 0) {
                val existing = current[existingIdx]
                val merged = existing.copy(
                    localPath = artifact.localPath ?: existing.localPath,
                    classCount = if (artifact.classCount > 0) artifact.classCount else existing.classCount
                )
                current[existingIdx] = merged
                _unpackedDexFiles.value = current.toList()
                return false
            }
            val updated = (listOf(artifact) + current).take(MAX_DEX_ARTIFACTS)
            _unpackedDexFiles.value = updated
            return true
        }
    }

    fun getJniMappingsForPackage(packageName: String): List<JniNativeMapping> =
        _jniMappings.value.filter { it.packageName == packageName }

    fun getJniMappingsForClass(packageName: String, fullClassName: String): List<JniNativeMapping> {
        val target = JniNativeMapping.normalizeJavaClassName(fullClassName)
        return _jniMappings.value.filter {
            it.packageName == packageName && it.normalizedClassName == target
        }
    }

    fun getJniMappingsForModule(packageName: String, moduleNameOrPath: String): List<JniNativeMapping> {
        val targetLib = moduleNameOrPath.substringAfterLast('/').substringAfterLast('!')
        return _jniMappings.value.filter {
            it.packageName == packageName && it.moduleName.equals(targetLib, ignoreCase = true)
        }
    }

    fun getUnpackedDexForPackage(packageName: String): List<UnpackedDexArtifact> =
        _unpackedDexFiles.value.filter { it.packageName == packageName }

    /**
     * Pulls all unpacked `.dex` / `.cdex` files dumped by `jni_dex_unpacker.js` from
     * `/data/data/<packageName>/cache/reshift_unpacked/` into ReShift's app-private storage so
     * [DexParser.parseDexFile] can memory-map and decompile them directly without root race conditions.
     */
    fun pullUnpackedDexFilesFromTarget(context: Context, packageName: String): List<UnpackedDexArtifact> {
        if (!InputValidator.validatePackageName(packageName)) return emptyList()

        val safePkg = InputValidator.escapeShellInput(packageName)
        val remoteDir = "/data/data/$safePkg/cache/reshift_unpacked"
        val localDir = File(context.filesDir, "unpacked_dex/$packageName").apply { mkdirs() }

        val lsOut = ShellExecutor.executeSimple("ls -1 $remoteDir 2>/dev/null", useRoot = true)
        val remoteFiles = lsOut.lines()
            .map { it.trim() }
            .filter { it.endsWith(".dex") || it.endsWith(".cdex") }

        val appUid = android.os.Process.myUid()
        for (fileName in remoteFiles) {
            if (fileName.contains("/") || fileName.contains("..")) continue
            val remoteFile = "$remoteDir/$fileName"
            val localFile = File(localDir, fileName)

            ShellExecutor.execute(
                "cp -f '$remoteFile' '${localFile.absolutePath}' && chown $appUid:$appUid '${localFile.absolutePath}' && chmod 600 '${localFile.absolutePath}'",
                useRoot = true
            )

            if (localFile.exists() && localFile.length() >= 0x70) {
                val (magic, classCount) = readDexHeaderQuick(localFile)
                recordUnpackedDex(
                    UnpackedDexArtifact(
                        packageName = packageName,
                        fileName = fileName,
                        remotePath = remoteFile,
                        localPath = localFile.absolutePath,
                        sizeBytes = localFile.length(),
                        magic = magic,
                        source = "Pulled from target cache",
                        classCount = classCount
                    )
                )
            }
        }

        // Also index any previously pulled local files
        localDir.listFiles()
            ?.filter { it.isFile && (it.name.endsWith(".dex") || it.name.endsWith(".cdex")) && it.length() >= 0x70 }
            ?.forEach { localFile ->
                val (magic, classCount) = readDexHeaderQuick(localFile)
                recordUnpackedDex(
                    UnpackedDexArtifact(
                        packageName = packageName,
                        fileName = localFile.name,
                        remotePath = "$remoteDir/${localFile.name}",
                        localPath = localFile.absolutePath,
                        sizeBytes = localFile.length(),
                        magic = magic,
                        source = "Cached Local Dump",
                        classCount = classCount
                    )
                )
            }

        persistForPackage(context, packageName)
        return getUnpackedDexForPackage(packageName)
    }

    /**
     * Ensures a single [UnpackedDexArtifact] is available locally in ReShift's filesDir.
     */
    fun ensureLocalDexFile(context: Context, artifact: UnpackedDexArtifact): File? {
        artifact.localPath?.let { path ->
            val existing = File(path)
            if (existing.exists() && existing.length() >= 0x70) return existing
        }

        if (!InputValidator.validatePackageName(artifact.packageName)) return null
        if (artifact.fileName.contains("/") || artifact.fileName.contains("..")) return null

        val localDir = File(context.filesDir, "unpacked_dex/${artifact.packageName}").apply { mkdirs() }
        val localFile = File(localDir, artifact.fileName)
        val appUid = android.os.Process.myUid()
        ShellExecutor.execute(
            "cp -f '${artifact.remotePath}' '${localFile.absolutePath}' && chown $appUid:$appUid '${localFile.absolutePath}' && chmod 600 '${localFile.absolutePath}'",
            useRoot = true
        )

        return if (localFile.exists() && localFile.length() >= 0x70) {
            recordUnpackedDex(artifact.copy(localPath = localFile.absolutePath))
            persistForPackage(context, artifact.packageName)
            localFile
        } else {
            null
        }
    }

    fun persistForPackage(context: Context, packageName: String) {
        if (!InputValidator.validatePackageName(packageName)) return
        try {
            val dir = File(context.filesDir, "runtime_unpack").apply { mkdirs() }
            val jniList = getJniMappingsForPackage(packageName)
            val dexList = getUnpackedDexForPackage(packageName)
            File(dir, "${packageName}_jni.json").writeText(gson.toJson(jniList))
            File(dir, "${packageName}_dex.json").writeText(gson.toJson(dexList))
        } catch (e: Exception) {
            Log.w(TAG, "Failed persisting runtime unpack data for $packageName: ${e.message}")
        }
    }

    fun loadPersistedForPackage(context: Context, packageName: String) {
        if (!InputValidator.validatePackageName(packageName)) return
        try {
            val dir = File(context.filesDir, "runtime_unpack")
            val jniFile = File(dir, "${packageName}_jni.json")
            if (jniFile.exists()) {
                val type = object : TypeToken<List<JniNativeMapping>>() {}.type
                val loaded: List<JniNativeMapping> = gson.fromJson(jniFile.readText(), type) ?: emptyList()
                loaded.asReversed().forEach { recordJniMapping(it) }
            }

            val dexFile = File(dir, "${packageName}_dex.json")
            if (dexFile.exists()) {
                val type = object : TypeToken<List<UnpackedDexArtifact>>() {}.type
                val loaded: List<UnpackedDexArtifact> = gson.fromJson(dexFile.readText(), type) ?: emptyList()
                loaded.asReversed().forEach { recordUnpackedDex(it) }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed loading persisted runtime unpack data for $packageName: ${e.message}")
        }
    }

    fun clearForPackage(context: Context?, packageName: String) {
        synchronized(lock) {
            _jniMappings.value = _jniMappings.value.filterNot { it.packageName == packageName }
            _unpackedDexFiles.value = _unpackedDexFiles.value.filterNot { it.packageName == packageName }
        }
        if (context != null && InputValidator.validatePackageName(packageName)) {
            runCatching {
                File(context.filesDir, "runtime_unpack/${packageName}_jni.json").delete()
                File(context.filesDir, "runtime_unpack/${packageName}_dex.json").delete()
            }
        }
    }

    fun clearAll() {
        synchronized(lock) {
            _jniMappings.value = emptyList()
            _unpackedDexFiles.value = emptyList()
        }
    }

    private fun readDexHeaderQuick(file: File): Pair<String, Int> {
        return try {
            RandomAccessFile(file, "r").use { raf ->
                val header = ByteArray(0x70)
                if (raf.read(header) < 0x70) return "dex" to 0
                val magic = buildString {
                    for (i in 0 until 7) {
                        val b = header[i].toInt() and 0xFF
                        append(if (b == 0x0A) ' ' else b.toChar())
                    }
                }.trim()
                val classDefsSize = ByteBuffer.wrap(header, 0x60, 4)
                    .order(ByteOrder.LITTLE_ENDIAN)
                    .int
                magic to maxOf(0, classDefsSize)
            }
        } catch (_: Exception) {
            "dex" to 0
        }
    }
}
