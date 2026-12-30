package ox.fzer0x.snakeloader.decompiler

import android.content.Context
import android.util.Log
import ox.fzer0x.snakeloader.ai.StaticAobScanner
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipFile

/**
 * Cached, thread-safe static binary context for a target native library (`.so`).
 *
 * Eliminates redundant disk `PT_LOAD` header parses and repeated 240-function UE4 VM helper
 * calibrations across Snapshot Diff Audit, Elite Pre-Solver, Verification Firewall, and Agent Tools.
 */
class NativeBinaryContext(
    val packageName: String,
    val moduleName: String,
    val soFile: File,
    val lastModified: Long,
    val fileLength: Long,
    val segmentMap: ElfBinaryAnalyzer.ElfSegmentMap,
    val isExtractedFromSplitApk: Boolean = false
) {
    val isUe4OrUe5: Boolean =
        moduleName.contains("UE4", ignoreCase = true) ||
            moduleName.contains("UE5", ignoreCase = true)

    @Volatile
    private var cachedUe4VmHelpers: Set<Long>? = null
    private val vmCalibrationLock = Any()
    private val unwrapCache = ConcurrentHashMap<Long, Long>()
    private val vtableCache = ConcurrentHashMap<String, Long>()

    fun isFileValid(): Boolean =
        soFile.exists() && soFile.isFile && soFile.lastModified() == lastModified && soFile.length() == fileLength

    /**
     * Returns cached UE4/UE5 Blueprint VM helper RVAs (`FFrame::StepCompiledIn`, `P_FINISH`, etc.),
     * calibrating once per binary instance.
     */
    fun getOrCalibrateUe4VmHelpers(sampleExecRvas: List<Long>): Set<Long> {
        cachedUe4VmHelpers?.let { return it }
        if (!segmentMap.is64Bit || sampleExecRvas.size < 4) return emptySet()
        synchronized(vmCalibrationLock) {
            cachedUe4VmHelpers?.let { return it }
            val calibrated = ElfBinaryAnalyzer.calibrateUe4VmHelpers(soFile, sampleExecRvas, segmentMap)
            cachedUe4VmHelpers = calibrated
            return calibrated
        }
    }

    /**
     * Cached wrapper around [ElfBinaryAnalyzer.unwrapUe4ExecThunk] with automatic fallback to
     * [ElfBinaryAnalyzer.resolveVirtualCallFromExecThunk] when the thunk dispatches virtually via `BLR`/`BR`.
     */
    fun unwrapUe4ExecThunkCached(
        execRva: Long,
        vmHelpers: Set<Long>,
        classHints: Collection<String> = emptyList()
    ): Long? {
        val cached = unwrapCache[execRva]
        if (cached != null) return cached.takeIf { it > 0L }

        val direct = if (vmHelpers.isNotEmpty()) {
            ElfBinaryAnalyzer.unwrapUe4ExecThunk(soFile, execRva, vmHelpers, segmentMap)
        } else null
        if (direct != null) {
            unwrapCache[execRva] = direct
            return direct
        }

        val virtualTarget = if (classHints.isNotEmpty()) {
            ElfBinaryAnalyzer.resolveVirtualCallFromExecThunk(
                file = soFile,
                execRva = execRva,
                classHints = classHints,
                segmentMap = segmentMap,
                vtableCache = vtableCache
            )?.targetFunctionRva
        } else null

        if (virtualTarget != null) {
            unwrapCache[execRva] = virtualTarget
            return virtualTarget
        }
        if (classHints.isEmpty()) {
            unwrapCache[execRva] = -1L
        }
        return null
    }

    fun scanAobRvas(
        patternHex: String,
        maxResults: Int = 3,
        executableOnly: Boolean = true
    ): List<ElfBinaryAnalyzer.AobRvaMatch> =
        ElfBinaryAnalyzer.scanAobRvas(
            file = soFile,
            patternHex = patternHex,
            maxResults = maxResults,
            executableOnly = executableOnly,
            segmentMap = segmentMap
        )

    fun readPrologueAob(rva: Long, instructionCount: Int = 6): String? =
        StaticAobScanner.readArm64PrologueAob(soFile, rva, instructionCount, segmentMap)

    fun generateAdaptiveUniqueAob(rva: Long): ElfBinaryAnalyzer.AdaptiveAobResult? =
        ElfBinaryAnalyzer.generateAdaptiveUniqueArm64Aob(soFile, rva, segmentMap)
}

/**
 * Process-wide cache & Split-APK-aware resolver for [NativeBinaryContext].
 *
 * Resolution order:
 * 1. Direct path (if `moduleName` is already an absolute file path on disk)
 * 2. Extracted `appInfo.nativeLibraryDir` (direct file or recursive subdirectory match)
 * 3. Split-APK / `extractNativeLibs=false` fallback: locates `lib/<abi>/<moduleName>` inside
 *    `sourceDir` + `splitSourceDirs` (preferring `arm64-v8a`), extracts atomically once into
 *    `cacheDir/native_so_cache`, and reuses the cached file across sessions.
 */
object NativeBinaryContextCache {
    private const val TAG = "NativeBinaryContext"
    private const val CACHE_DIR_NAME = "native_so_cache"
    private const val MAX_CACHE_ENTRIES = 8

    private val contextCache = ConcurrentHashMap<String, NativeBinaryContext>()
    private val extractionLocks = ConcurrentHashMap<String, Any>()

    private val abiPriority = listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")

    fun resolve(
        context: Context,
        packageName: String,
        moduleName: String
    ): NativeBinaryContext? {
        val cleanModule = moduleName.trim()
        if (cleanModule.isBlank()) return null

        val cacheKey = "${packageName.lowercase(Locale.US)}::${cleanModule.lowercase(Locale.US)}"
        contextCache[cacheKey]?.let { existing ->
            if (existing.isFileValid()) return existing
            contextCache.remove(cacheKey, existing)
        }

        val resolvedPair: Pair<File, Boolean>? = runCatching {
            // 1. Direct absolute path
            val direct = File(cleanModule)
            if (direct.exists() && direct.isFile) {
                return@runCatching direct to false
            }

            val pm = context.packageManager
            val appInfo = pm.getApplicationInfo(packageName, 0)

            // 2. Extracted nativeLibraryDir (direct + recursive subdir check)
            val libDir = appInfo.nativeLibraryDir
            if (!libDir.isNullOrBlank()) {
                val dir = File(libDir)
                val exact = File(dir, cleanModule)
                if (exact.exists() && exact.isFile) {
                    return@runCatching exact to false
                }
                if (dir.exists() && dir.isDirectory) {
                    val nested = dir.walkTopDown()
                        .maxDepth(3)
                        .firstOrNull { it.isFile && it.name.equals(cleanModule, ignoreCase = true) }
                    if (nested != null) {
                        return@runCatching nested to false
                    }
                }
            }

            // 3. Split-APK / extractNativeLibs=false fallback
            val apkPaths = buildList {
                appInfo.sourceDir?.takeIf { it.isNotBlank() }?.let { add(it) }
                appInfo.splitSourceDirs?.filter { it.isNotBlank() }?.let { addAll(it) }
            }
            if (apkPaths.isEmpty()) return@runCatching null

            val versionStamp = runCatching {
                pm.getPackageInfo(packageName, 0).longVersionCode
            }.getOrDefault(0L)

            extractFromApksIfNeeded(
                cacheRoot = File(context.cacheDir, CACHE_DIR_NAME),
                packageName = packageName,
                moduleName = cleanModule,
                versionStamp = versionStamp,
                apkPaths = apkPaths
            )?.let { it to true }
        }.getOrElse { e ->
            Log.w(TAG, "Failed resolving native module '$cleanModule' for $packageName: ${e.message}")
            null
        }

        val (soFile, fromSplitApk) = resolvedPair ?: return null
        val segMap = ElfBinaryAnalyzer.parseSegmentMap(soFile)
        val built = NativeBinaryContext(
            packageName = packageName,
            moduleName = soFile.name,
            soFile = soFile,
            lastModified = soFile.lastModified(),
            fileLength = soFile.length(),
            segmentMap = segMap,
            isExtractedFromSplitApk = fromSplitApk
        )

        if (contextCache.size >= MAX_CACHE_ENTRIES) {
            contextCache.clear()
        }
        contextCache[cacheKey] = built
        return built
    }

    /**
     * Pure helper (also unit-testable without Android Context) that finds the highest-priority ABI
     * matching [moduleName] inside [apkPaths] and atomically extracts it into [cacheRoot].
     */
    internal fun extractFromApksIfNeeded(
        cacheRoot: File,
        packageName: String,
        moduleName: String,
        versionStamp: Long,
        apkPaths: List<String>
    ): File? {
        data class ZipCandidate(val apkPath: String, val entryName: String, val abiRank: Int, val crc: Long, val size: Long)

        val candidates = mutableListOf<ZipCandidate>()
        for (apkPath in apkPaths) {
            val apkFile = File(apkPath)
            if (!apkFile.exists() || !apkFile.isFile) continue
            runCatching {
                ZipFile(apkFile).use { zip ->
                    val entries = zip.entries()
                    while (entries.hasMoreElements()) {
                        val entry = entries.nextElement()
                        if (entry.isDirectory) continue
                        if (!entry.name.startsWith("lib/")) continue
                        val fileName = entry.name.substringAfterLast('/')
                        if (!fileName.equals(moduleName, ignoreCase = true)) continue
                        val abi = entry.name.split('/').getOrNull(1).orEmpty()
                        val rank = abiPriority.indexOf(abi).let { if (it >= 0) it else abiPriority.size }
                        candidates.add(ZipCandidate(apkPath, entry.name, rank, entry.crc, entry.size))
                    }
                }
            }
        }

        val best = candidates.minByOrNull { it.abiRank } ?: return null
        val safePkg = packageName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val safeMod = moduleName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val targetName = "${safePkg}_v${versionStamp}_${java.lang.Long.toHexString(best.crc)}_$safeMod"
        val lock = extractionLocks.computeIfAbsent(targetName) { Any() }

        synchronized(lock) {
            if (!cacheRoot.exists()) cacheRoot.mkdirs()
            val outFile = File(cacheRoot, targetName)
            if (outFile.exists() && outFile.isFile && (best.size <= 0L || outFile.length() == best.size)) {
                return outFile
            }

            // Prune stale cached versions of the same package + module before extracting
            val stalePrefix = "${safePkg}_v"
            val staleSuffix = "_$safeMod"
            cacheRoot.listFiles()?.forEach { existing ->
                if (existing.name.startsWith(stalePrefix) && existing.name.endsWith(staleSuffix) && existing.name != targetName) {
                    runCatching { existing.delete() }
                }
            }

            val tmpFile = File(cacheRoot, "$targetName.tmp.${System.nanoTime()}")
            return runCatching {
                ZipFile(File(best.apkPath)).use { zip ->
                    val entry = zip.getEntry(best.entryName) ?: return@runCatching null
                    zip.getInputStream(entry).use { input ->
                        FileOutputStream(tmpFile).use { output ->
                            input.copyTo(output, bufferSize = 64 * 1024)
                        }
                    }
                }
                if (outFile.exists()) outFile.delete()
                if (!tmpFile.renameTo(outFile)) {
                    tmpFile.copyTo(outFile, overwrite = true)
                    tmpFile.delete()
                }
                safeLogI("Extracted split-APK library '${best.entryName}' -> ${outFile.absolutePath} (${outFile.length() / (1024 * 1024)} MB)")
                outFile
            }.getOrElse { e ->
                runCatching { tmpFile.delete() }
                safeLogW("Failed extracting '${best.entryName}' from ${best.apkPath}: ${e.message}")
                null
            }
        }
    }

    private fun safeLogI(msg: String) {
        runCatching { Log.i(TAG, msg) }
    }

    private fun safeLogW(msg: String) {
        runCatching { Log.w(TAG, msg) }
    }

    fun clear() {
        contextCache.clear()
    }
}
