package ox.fzer0x.snakeloader.patcher

import android.content.Context
import android.content.pm.PackageManager
import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.tukaani.xz.XZInputStream
import ox.fzer0x.snakeloader.utils.ShellExecutor
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.GZIPInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

enum class GadgetInteractionMode(val label: String) {
    LISTEN("Listen (Remote / USB)"),
    CONNECT("Connect (Reverse TCP)"),
    SCRIPT("Embedded Script (Standalone)"),
    SCRIPT_DIRECTORY("Script Dir (Hot-Reload)")
}

enum class GadgetOnLoad(val wireValue: String, val label: String) {
    WAIT("wait", "Wait for Frida attach"),
    RESUME("resume", "Resume immediately")
}

enum class GadgetRuntime(val wireValue: String, val label: String) {
    DEFAULT("", "Auto"),
    QJS("qjs", "QuickJS (qjs)"),
    V8("v8", "V8 Engine (v8)")
}

enum class GadgetPortConflict(val wireValue: String, val label: String) {
    FAIL("fail", "Fail on conflict"),
    PICK_NEXT("pick-next", "Pick next port")
}

enum class GadgetSourcePreset(
    val id: String,
    val label: String,
    val githubRepo: String?,
    val description: String,
    val fallbackTag: String? = null,
    val fallbackAssetPrefix: String? = null,
    val fallbackAssetExtension: String = ".so.xz"
) {
    OFFICIAL(
        id = "official",
        label = "Official Frida",
        githubRepo = "frida/frida",
        description = "Official frida/frida releases",
        fallbackAssetPrefix = "frida-gadget",
        fallbackAssetExtension = ".so.xz"
    ),
    UNDETECTED(
        id = "undetected",
        label = "Undetected Frida",
        githubRepo = "zer0def/undetected-frida",
        description = "Active anti-Frida builds (zer0def/undetected-frida)",
        fallbackTag = "17.32.3",
        fallbackAssetPrefix = "undetected-frida-gadget",
        fallbackAssetExtension = ".so.xz"
    ),
    FLORIDA(
        id = "florida",
        label = "Florida",
        githubRepo = "Ylarod/Florida",
        description = "Anti-Frida patched (Ylarod/Florida, auto-skips empty releases)",
        fallbackTag = "17.9.1",
        fallbackAssetPrefix = "florida-gadget",
        fallbackAssetExtension = ".so.gz"
    ),
    STRONGR(
        id = "strongr",
        label = "StrongR",
        githubRepo = "hzzheyang/strongR-frida-android",
        description = "StrongR-Frida / Hluda builds (auto-skips empty releases)",
        fallbackTag = "16.5.6",
        fallbackAssetPrefix = "hluda-gadget",
        fallbackAssetExtension = ".so.gz"
    ),
    CUSTOM(
        id = "custom",
        label = "Custom Repo/URL",
        githubRepo = null,
        description = "Custom GitHub owner/repo or direct .so/.xz/.gz URL"
    );

    fun buildDirectFallbackAsset(abi: String, versionOverride: String? = null): Triple<String, String, String>? {
        val repo = githubRepo ?: return null
        val prefix = fallbackAssetPrefix ?: return null
        val tag = versionOverride?.trim()?.takeIf { it.isNotBlank() } ?: fallbackTag ?: return null
        val fridaArch = FridaApkPatcherEngine.abiToFridaArch(abi)
        val fileName = "$prefix-$tag-android-$fridaArch$fallbackAssetExtension"
        val url = "https://github.com/$repo/releases/download/$tag/$fileName"
        return Triple(tag, fileName, url)
    }
}

data class StealthLibPair(
    val gadgetLibName: String,
    val scriptLibName: String
)

data class XapkManifestInfo(
    val packageName: String?,
    val appName: String?,
    val versionCode: String?,
    val versionName: String?,
    val baseApkFileName: String? = null
)

data class ExtractedApkSet(
    val baseApk: File,
    val splitApks: List<File>,
    val isBundleArchive: Boolean,
    val obbFiles: List<File> = emptyList(),
    val isXapk: Boolean = false,
    val xapkManifest: XapkManifestInfo? = null
) {
    val allApks: List<File> get() = listOf(baseApk) + splitApks
}

data class ApkInspectionResult(
    val apkFile: File,
    val fileSizeBytes: Long,
    val abis: List<String>,
    val nativeLibsByAbi: Map<String, List<String>>,
    val recommendedTargetLib: String?,
    val alreadyHasFridaGadget: Boolean,
    val packageName: String? = null,
    val appLabel: String? = null,
    val originalSigningBlock: ApkSigningBlockInfo? = null,
    val splitApkFiles: List<File> = emptyList(),
    val nativeLibSourceApkByAbi: Map<String, File> = emptyMap(),
    val manifestInfo: ManifestInspectionInfo? = null,
    val detectedFrameworks: List<String> = emptyList(),
    val originalCertSha256: String? = null
) {
    val isSplitBundle: Boolean get() = splitApkFiles.isNotEmpty()
    val allApkFiles: List<File> get() = listOf(apkFile) + splitApkFiles
}

enum class GadgetInjectionMethod(val label: String) {
    ELF_DT_NEEDED("ELF DT_NEEDED (.so)"),
    DEX_CONTENT_PROVIDER("DEX ContentProvider (No .so)")
}

data class ApkPatchConfig(
    val inputApk: File,
    val outputApk: File,
    val targetAbis: Set<String>,
    val targetSoName: String,
    val gadgetLibName: String = "libfrida-gadget.so",
    val mode: GadgetInteractionMode = GadgetInteractionMode.LISTEN,
    val listenAddress: String = "127.0.0.1",
    val listenPort: Int = 27042,
    val onLoad: GadgetOnLoad = GadgetOnLoad.WAIT,
    val runtime: GadgetRuntime = GadgetRuntime.DEFAULT,
    val onPortConflict: GadgetPortConflict = GadgetPortConflict.FAIL,
    val scriptDirectoryPath: String = "/data/local/tmp/frida_scripts",
    val embeddedScriptContent: String? = null,
    val embeddedScriptName: String = "libfrida-script.so",
    val manifestOptions: ManifestPatchOptions = ManifestPatchOptions(),
    val patchGadgetSoname: Boolean = true,
    val injectionMethod: GadgetInjectionMethod = GadgetInjectionMethod.ELF_DT_NEEDED,
    val prependDtNeeded: Boolean = false,
    val packageNameForProvider: String? = null,
    val signingOptions: ApkSigningOptions = ApkSigningOptions()
)

data class ApkPatchOutcome(
    val outputApk: File,
    val patchedAbis: List<String>,
    val targetSoName: String,
    val gadgetLibName: String,
    val configEntryName: String,
    val elfStrategyByAbi: Map<String, ElfDtNeededPatcher.PatchStrategy>,
    val outputSizeBytes: Long,
    val signatureReport: ApkSignatureReport? = null,
    val installApkFiles: List<File> = listOf(outputApk),
    val bundleArchiveFile: File? = null,
    val resignedSplitCount: Int = 0,
    val manifestPatched: Boolean = false,
    val sonamePatchedAbis: List<String> = emptyList(),
    val injectionMethod: GadgetInjectionMethod = GadgetInjectionMethod.ELF_DT_NEEDED,
    val injectedDexEntryName: String? = null,
    val isXapkBundle: Boolean = false,
    val packagedObbCount: Int = 0
) {
    val isSplitBundle: Boolean get() = installApkFiles.size > 1
}

/**
 * End-to-end On-Device Frida Gadget APK Patcher Engine:
 * 1. Inspects APK ABIs & native `.so` libraries
 * 2. Resolves / downloads ABI-matched `frida-gadget.so` (verified via ELF `e_machine`)
 * 3. Injects `DT_NEEDED` into target `.so` via [ElfDtNeededPatcher]
 * 4. Embeds `libfrida-gadget.so`, `libfrida-gadget.config.so`, and optional embedded JS script
 * 5. Repackages APK with Android 11+ compliant 4KB alignment for `.so` & 4-byte alignment for `resources.arsc`
 * 6. Signs final APK with v1 + v2 + v3 signatures via [ApkSignerHelper]
 */
object FridaApkPatcherEngine {

    private const val GITHUB_LATEST_URL = "https://api.github.com/repos/frida/frida/releases/latest"

    private val preferredTargetOrder = listOf(
        "libil2cpp.so",
        "libUE4.so",
        "libUnreal.so",
        "libmain.so",
        "libunity.so",
        "libflutter.so",
        "libapp.so",
        "libreactnativejni.so",
        "libcocos2dcpp.so",
        "libcocos2dlua.so"
    )

    private val abiSortOrder = listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")

    private const val STREAM_BUFFER_SIZE = 64 * 1024

    /**
     * Extracts either a single `.apk` or a Split-APK bundle archive (`.apks`, `.xapk`, `.apkm`)
     * into [extractDir], returning the identified base APK and all companion split APKs.
     */
    fun extractBundleApks(archiveFile: File, extractDir: File): ExtractedApkSet {
        require(archiveFile.exists() && archiveFile.isFile) {
            "Archive file does not exist: ${archiveFile.absolutePath}"
        }

        var hasRootManifest = false
        var hasXapkManifestJson = false
        var xapkManifest: XapkManifestInfo? = null
        val nestedApkEntries = mutableListOf<String>()
        val nestedObbEntries = mutableListOf<String>()

        ZipFile(archiveFile).use { zip ->
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val e = entries.nextElement()
                if (e.isDirectory) continue
                if (e.name == "AndroidManifest.xml") {
                    hasRootManifest = true
                } else if (e.name.equals("manifest.json", ignoreCase = true)) {
                    hasXapkManifestJson = true
                    xapkManifest = runCatching {
                        val jsonStr = zip.getInputStream(e).bufferedReader().use { it.readText() }
                        parseXapkManifestJson(jsonStr)
                    }.getOrNull()
                } else if (e.name.endsWith(".apk", ignoreCase = true)) {
                    nestedApkEntries.add(e.name)
                } else if (e.name.endsWith(".obb", ignoreCase = true)) {
                    nestedObbEntries.add(e.name)
                }
            }
        }

        // Standard single APK (contains AndroidManifest.xml at archive root)
        if (hasRootManifest || nestedApkEntries.isEmpty()) {
            return ExtractedApkSet(
                baseApk = archiveFile,
                splitApks = emptyList(),
                isBundleArchive = false
            )
        }

        val isXapk = hasXapkManifestJson ||
            archiveFile.name.endsWith(".xapk", ignoreCase = true) ||
            nestedObbEntries.isNotEmpty()

        // Split-APK / XAPK bundle (.apks / .xapk / .apkm)
        if (extractDir.exists()) extractDir.deleteRecursively()
        extractDir.mkdirs()
        val canonicalExtractDir = extractDir.canonicalPath

        val extractedApks = mutableListOf<File>()
        val extractedObbs = mutableListOf<File>()
        ZipFile(archiveFile).use { zip ->
            val usedNames = HashSet<String>()
            for (entryName in nestedApkEntries.sorted()) {
                val entry = zip.getEntry(entryName) ?: continue
                val baseFileName = File(entryName).name.replace(Regex("[^A-Za-z0-9._-]"), "_")
                var safeName = if (baseFileName.endsWith(".apk", true)) baseFileName else "$baseFileName.apk"
                var suffix = 1
                while (!usedNames.add(safeName.lowercase(Locale.US))) {
                    val stem = safeName.removeSuffix(".apk")
                    safeName = "${stem}_${suffix++}.apk"
                }

                val outFile = File(extractDir, safeName)
                require(outFile.canonicalPath.startsWith(canonicalExtractDir + File.separator)) {
                    "Blocked suspicious ZIP entry path: $entryName"
                }

                zip.getInputStream(entry).use { input ->
                    BufferedOutputStream(FileOutputStream(outFile), STREAM_BUFFER_SIZE).use { output ->
                        input.copyTo(output, bufferSize = STREAM_BUFFER_SIZE)
                    }
                }
                extractedApks.add(outFile)
            }

            if (nestedObbEntries.isNotEmpty()) {
                val obbDir = File(extractDir, "obb").apply { mkdirs() }
                val canonicalObbDir = obbDir.canonicalPath
                for (entryName in nestedObbEntries.sorted()) {
                    val entry = zip.getEntry(entryName) ?: continue
                    val safeObbName = File(entryName).name.replace(Regex("[^A-Za-z0-9._-]"), "_")
                    val outObb = File(obbDir, safeObbName)
                    require(outObb.canonicalPath.startsWith(canonicalObbDir + File.separator)) {
                        "Blocked suspicious OBB entry path: $entryName"
                    }
                    zip.getInputStream(entry).use { input ->
                        BufferedOutputStream(FileOutputStream(outObb), STREAM_BUFFER_SIZE).use { output ->
                            input.copyTo(output, bufferSize = STREAM_BUFFER_SIZE)
                        }
                    }
                    extractedObbs.add(outObb)
                }
            }
        }

        require(extractedApks.isNotEmpty()) {
            "No .apk files found inside bundle archive '${archiveFile.name}'"
        }

        val manifestBaseFile = xapkManifest?.baseApkFileName?.let { manifestBase ->
            extractedApks.firstOrNull { it.name.equals(manifestBase, ignoreCase = true) }
        }
        val baseApk = manifestBaseFile ?: identifyBaseApk(extractedApks)
        val splits = extractedApks.filter { it != baseApk }
        return ExtractedApkSet(
            baseApk = baseApk,
            splitApks = splits,
            isBundleArchive = true,
            obbFiles = extractedObbs,
            isXapk = isXapk,
            xapkManifest = xapkManifest
        )
    }

    fun parseXapkManifestJson(jsonText: String): XapkManifestInfo {
        val root = JsonParser.parseString(jsonText).asJsonObject
        val pkg = root.get("package_name")?.asString?.takeIf { it.isNotBlank() }
        val appName = root.get("name")?.asString?.takeIf { it.isNotBlank() }
        val verCode = root.get("version_code")?.asString?.takeIf { it.isNotBlank() }
        val verName = root.get("version_name")?.asString?.takeIf { it.isNotBlank() }
        var baseApkName: String? = null
        val splitArray = root.getAsJsonArray("split_apks")
        if (splitArray != null) {
            for (el in splitArray) {
                val obj = el.asJsonObject
                val id = obj.get("id")?.asString
                val file = obj.get("file")?.asString
                if (id.equals("base", ignoreCase = true) && !file.isNullOrBlank()) {
                    baseApkName = File(file).name
                    break
                }
            }
        }
        if (baseApkName == null && pkg != null) {
            baseApkName = "$pkg.apk"
        }
        return XapkManifestInfo(
            packageName = pkg,
            appName = appName,
            versionCode = verCode,
            versionName = verName,
            baseApkFileName = baseApkName
        )
    }

    /**
     * Packages signed APK(s) + optional `.obb` expansion files into an APKPure-compatible `.xapk`
     * archive (with `manifest.json`, 4-byte aligned `STORED` APKs and `STORED` OBBs via streaming).
     */
    fun packageXapkArchive(
        outputXapk: File,
        signedApks: List<File>,
        obbFiles: List<File>,
        packageName: String,
        appLabel: String? = null,
        xapkManifest: XapkManifestInfo? = null
    ) {
        require(signedApks.isNotEmpty()) { "At least one signed APK is required to build .xapk" }
        val validObbs = obbFiles.filter { it.exists() && it.isFile }

        val manifestJson = JsonObject().apply {
            addProperty("xapk_version", 2)
            addProperty("package_name", packageName)
            addProperty("name", appLabel ?: xapkManifest?.appName ?: packageName)
            addProperty("version_code", xapkManifest?.versionCode ?: "1")
            addProperty("version_name", xapkManifest?.versionName ?: "1.0")
            addProperty("total_size", signedApks.sumOf { it.length() } + validObbs.sumOf { it.length() })

            val splitsArr = com.google.gson.JsonArray()
            signedApks.forEachIndexed { idx, apk ->
                val obj = JsonObject()
                obj.addProperty("file", apk.name)
                obj.addProperty("id", if (idx == 0) "base" else apk.nameWithoutExtension)
                splitsArr.add(obj)
            }
            add("split_apks", splitsArr)

            if (validObbs.isNotEmpty()) {
                val expArr = com.google.gson.JsonArray()
                for (obb in validObbs) {
                    val installPath = "Android/obb/$packageName/${obb.name}"
                    val obj = JsonObject()
                    obj.addProperty("file", installPath)
                    obj.addProperty("install_location", "EXTERNAL_STORAGE")
                    obj.addProperty("install_path", installPath)
                    expArr.add(obj)
                }
                add("expansions", expArr)
            }
        }
        val manifestBytes = GsonBuilder().setPrettyPrinting().create().toJson(manifestJson).toByteArray(Charsets.UTF_8)

        outputXapk.parentFile?.mkdirs()
        if (outputXapk.exists()) outputXapk.delete()

        FileOutputStream(outputXapk).use { fos ->
            val counter = CountingOutputStream(BufferedOutputStream(fos, STREAM_BUFFER_SIZE))
            ZipOutputStream(counter).use { zos ->
                writeStoredAlignedBytes(zos, counter, "manifest.json", manifestBytes, alignment = 4)
                for (apk in signedApks) {
                    writeStoredAlignedFile(zos, counter, apk.name, apk, alignment = 4)
                }
                for (obb in validObbs) {
                    val entryPath = "Android/obb/$packageName/${obb.name}"
                    writeStoredAlignedFile(zos, counter, entryPath, obb, alignment = 4)
                }
            }
        }
    }

    private fun safePackageName(packageName: String): String {
        val clean = packageName.trim()
        require(clean.matches(Regex("[A-Za-z0-9._]+"))) { "Invalid package name: $packageName" }
        return clean
    }

    /**
     * Detects installed `.obb` files in `/sdcard/Android/obb/<packageName>/` (tries direct FS first,
     * falls back to root shell on Android 11+ scoped storage).
     */
    suspend fun detectInstalledObbFiles(packageName: String): List<String> = withContext(Dispatchers.IO) {
        val pkg = runCatching { safePackageName(packageName) }.getOrNull() ?: return@withContext emptyList()
        val obbDir = File("/sdcard/Android/obb/$pkg")
        val direct = runCatching {
            obbDir.listFiles()?.filter { it.isFile && it.name.endsWith(".obb", true) }?.map { it.name }.orEmpty()
        }.getOrDefault(emptyList())
        if (direct.isNotEmpty()) return@withContext direct.sorted()

        val res = ShellExecutor.execute("ls -1 /sdcard/Android/obb/$pkg/*.obb 2>/dev/null", useRoot = true)
        if (!res.isSuccess) return@withContext emptyList()
        res.stdout.lineSequence()
            .map { it.trim() }
            .filter { it.endsWith(".obb", true) }
            .map { File(it).name }
            .distinct()
            .sorted()
            .toList()
    }

    /**
     * Checks whether a ReShift OBB backup folder exists at `/sdcard/Android/obb/<packageName>.reshift_bak`.
     */
    suspend fun hasObbBackup(packageName: String): Boolean = withContext(Dispatchers.IO) {
        val pkg = runCatching { safePackageName(packageName) }.getOrNull() ?: return@withContext false
        val bakDir = File("/sdcard/Android/obb/$pkg.reshift_bak")
        if (bakDir.exists() && bakDir.isDirectory) return@withContext true
        ShellExecutor.execute("[ -d /sdcard/Android/obb/$pkg.reshift_bak ]", useRoot = true).isSuccess
    }

    /**
     * Atomically renames `/sdcard/Android/obb/<pkg>` -> `/sdcard/Android/obb/<pkg>.reshift_bak`
     * so Android does not delete game OBB data when the user uninstalls the original APK.
     */
    suspend fun backupInstalledObb(packageName: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val pkg = safePackageName(packageName)
            val src = File("/sdcard/Android/obb/$pkg")
            val dst = File("/sdcard/Android/obb/$pkg.reshift_bak")
            if (src.exists() && src.isDirectory && !dst.exists() && src.renameTo(dst)) {
                return@runCatching "OBB backed up to ${dst.name}"
            }
            val cmd = "if [ -d /sdcard/Android/obb/$pkg ]; then rm -rf /sdcard/Android/obb/$pkg.reshift_bak && mv /sdcard/Android/obb/$pkg /sdcard/Android/obb/$pkg.reshift_bak; else exit 1; fi"
            val res = ShellExecutor.execute(cmd, useRoot = true)
            if (!res.isSuccess) {
                throw IllegalStateException("Could not back up OBB folder (root or storage access required): ${res.stderr.ifBlank { res.stdout }}")
            }
            "OBB backed up safely to /sdcard/Android/obb/$pkg.reshift_bak"
        }
    }

    /**
     * Restores `/sdcard/Android/obb/<pkg>.reshift_bak` back to `/sdcard/Android/obb/<pkg>` and
     * grants `READ_EXTERNAL_STORAGE` (when root is available) so Unity/Unreal OBB loaders work immediately.
     */
    suspend fun restoreObbBackup(packageName: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val pkg = safePackageName(packageName)
            val bak = File("/sdcard/Android/obb/$pkg.reshift_bak")
            val dst = File("/sdcard/Android/obb/$pkg")
            if (bak.exists() && bak.isDirectory && (!dst.exists() || dst.listFiles().isNullOrEmpty())) {
                if (dst.exists()) dst.deleteRecursively()
                if (bak.renameTo(dst)) {
                    ShellExecutor.execute("pm grant $pkg android.permission.READ_EXTERNAL_STORAGE 2>/dev/null", useRoot = true)
                    return@runCatching "OBB restored to /sdcard/Android/obb/$pkg"
                }
            }
            val cmd = "if [ -d /sdcard/Android/obb/$pkg.reshift_bak ]; then rm -rf /sdcard/Android/obb/$pkg && mv /sdcard/Android/obb/$pkg.reshift_bak /sdcard/Android/obb/$pkg && chmod -R 0775 /sdcard/Android/obb/$pkg && pm grant $pkg android.permission.READ_EXTERNAL_STORAGE 2>/dev/null; true; else exit 1; fi"
            val res = ShellExecutor.execute(cmd, useRoot = true)
            if (!res.isSuccess) {
                throw IllegalStateException("Could not restore OBB backup: ${res.stderr.ifBlank { res.stdout }}")
            }
            "OBB restored to /sdcard/Android/obb/$pkg (+ READ_EXTERNAL_STORAGE granted)"
        }
    }

    /**
     * Deploys `.obb` files extracted from an `.xapk` bundle into `/sdcard/Android/obb/<packageName>/`.
     */
    suspend fun deployExtractedObbs(packageName: String, obbFiles: List<File>): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val pkg = safePackageName(packageName)
            val valid = obbFiles.filter { it.exists() && it.isFile }
            require(valid.isNotEmpty()) { "No extracted OBB files to deploy." }

            val targetDir = File("/sdcard/Android/obb/$pkg")
            var deployedDirect = false
            runCatching {
                targetDir.mkdirs()
                if (targetDir.exists() && targetDir.canWrite()) {
                    for (obb in valid) {
                        obb.copyTo(File(targetDir, obb.name), overwrite = true)
                    }
                    deployedDirect = true
                }
            }
            if (!deployedDirect) {
                val cmds = buildString {
                    append("mkdir -p /sdcard/Android/obb/$pkg")
                    for (obb in valid) {
                        append(" && cp -f '${obb.absolutePath}' '/sdcard/Android/obb/$pkg/${obb.name}'")
                    }
                    append(" && chmod -R 0775 /sdcard/Android/obb/$pkg")
                    append(" && pm grant $pkg android.permission.READ_EXTERNAL_STORAGE 2>/dev/null; true")
                }
                val res = ShellExecutor.execute(cmds, useRoot = true)
                if (!res.isSuccess) {
                    throw IllegalStateException("Failed to deploy XAPK OBB(s): ${res.stderr.ifBlank { res.stdout }}")
                }
            } else {
                ShellExecutor.execute("pm grant $pkg android.permission.READ_EXTERNAL_STORAGE 2>/dev/null", useRoot = true)
            }
            "Deployed ${valid.size} OBB file(s) to /sdcard/Android/obb/$pkg"
        }
    }

    /**
     * Identifies the base APK in a Split-APK set (prefers `base.apk`, otherwise picks the APK
     * containing `classes.dex` or `resources.arsc` that is not named `split_*` / `config.*`).
     */
    private fun identifyBaseApk(apks: List<File>): File {
        apks.firstOrNull { it.name.equals("base.apk", ignoreCase = true) }?.let { return it }
        apks.firstOrNull { apk ->
            val lower = apk.name.lowercase(Locale.US)
            !lower.startsWith("split_") && !lower.startsWith("config.") && hasDexOrResources(apk)
        }?.let { return it }
        apks.firstOrNull { hasDexOrResources(it) }?.let { return it }
        return apks.maxByOrNull { it.length() } ?: apks.first()
    }

    private fun hasDexOrResources(apk: File): Boolean = runCatching {
        ZipFile(apk).use { z ->
            z.getEntry("classes.dex") != null || z.getEntry("resources.arsc") != null
        }
    }.getOrDefault(false)

    fun inspectApk(apkFile: File, context: Context? = null): ApkInspectionResult =
        inspectApkSet(baseApk = apkFile, splitApks = emptyList(), context = context)

    /**
     * Inspects a single APK or a complete Split-APK set (`baseApk` + `splitApks`), aggregating
     * all ABIs and native `.so` libraries across every APK in the set and tracking which APK owns
     * each ABI's native libraries.
     */
    fun inspectApkSet(
        baseApk: File,
        splitApks: List<File>,
        context: Context? = null
    ): ApkInspectionResult {
        require(baseApk.exists() && baseApk.isFile) { "APK file does not exist: ${baseApk.absolutePath}" }
        val validSplits = splitApks.filter { it.exists() && it.isFile && it != baseApk }
        val allApks = listOf(baseApk) + validSplits

        val libsByAbi = LinkedHashMap<String, MutableList<String>>()
        val sourceApkByAbi = LinkedHashMap<String, File>()
        var hasGadget = false
        var totalSize = 0L

        for (apk in allApks) {
            totalSize += apk.length()
            ZipFile(apk).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val e = entries.nextElement()
                    if (e.isDirectory) continue
                    if (e.name.startsWith("lib/") && e.name.endsWith(".so")) {
                        val parts = e.name.split('/')
                        if (parts.size == 3) {
                            val abi = parts[1]
                            val soName = parts[2]
                            if (soName.contains("frida-gadget", ignoreCase = true)) {
                                hasGadget = true
                            }
                            libsByAbi.getOrPut(abi) { mutableListOf() }.add(soName)
                            sourceApkByAbi.putIfAbsent(abi, apk)
                        }
                    }
                }
            }
        }

        val sortedAbis = libsByAbi.keys.sortedBy { abi ->
            abiSortOrder.indexOf(abi).let { if (it >= 0) it else abiSortOrder.size }
        }
        val normalizedMap = LinkedHashMap<String, List<String>>()
        for (abi in sortedAbis) {
            normalizedMap[abi] = libsByAbi[abi].orEmpty().distinct().sorted()
        }

        val allLibs = normalizedMap.values.flatten().distinct()
        val recommended = preferredTargetOrder.firstOrNull { pref ->
            allLibs.any { it.equals(pref, ignoreCase = true) }
        }?.let { pref -> allLibs.first { it.equals(pref, ignoreCase = true) } }
            ?: allLibs.firstOrNull { !it.contains("frida", ignoreCase = true) }

        var pkgName: String? = null
        var appLabel: String? = null
        if (context != null) {
            runCatching {
                val pm = context.packageManager
                @Suppress("DEPRECATION")
                val info = pm.getPackageArchiveInfo(baseApk.absolutePath, PackageManager.GET_META_DATA)
                pkgName = info?.packageName
                val appInfo = info?.applicationInfo
                if (appInfo != null) {
                    appInfo.sourceDir = baseApk.absolutePath
                    appInfo.publicSourceDir = baseApk.absolutePath
                    appLabel = pm.getApplicationLabel(appInfo)?.toString()
                }
            }
        }

        val manifestInfo = runCatching {
            ZipFile(baseApk).use { z ->
                val manifestEntry = z.getEntry("AndroidManifest.xml") ?: return@use null
                val bytes = z.getInputStream(manifestEntry).use { it.readBytes() }
                AxmlManifestPatcher.inspectManifest(bytes)
            }
        }.getOrNull()

        val frameworks = detectFrameworks(allLibs)
        val origCertFp = runCatching {
            ApkSignerHelper.verifyApkSignature(baseApk).certSha256Fingerprint
        }.getOrNull()

        return ApkInspectionResult(
            apkFile = baseApk,
            fileSizeBytes = totalSize,
            abis = sortedAbis,
            nativeLibsByAbi = normalizedMap,
            recommendedTargetLib = recommended,
            alreadyHasFridaGadget = hasGadget,
            packageName = pkgName,
            appLabel = appLabel,
            originalSigningBlock = ApkSignerHelper.inspectApkSigningBlock(baseApk),
            splitApkFiles = validSplits,
            nativeLibSourceApkByAbi = sourceApkByAbi,
            manifestInfo = manifestInfo,
            detectedFrameworks = frameworks,
            originalCertSha256 = origCertFp
        )
    }

    private fun detectFrameworks(soNames: List<String>): List<String> {
        val lower = soNames.map { it.lowercase(Locale.US) }.toSet()
        val found = mutableListOf<String>()
        if ("libil2cpp.so" in lower) found.add("Unity (IL2CPP)")
        else if ("libunity.so" in lower || "libmono.so" in lower) found.add("Unity (Mono)")
        if ("libue4.so" in lower || "libunreal.so" in lower) found.add("Unreal Engine")
        if ("libflutter.so" in lower) found.add("Flutter")
        if ("libreactnativejni.so" in lower || "libhermes.so" in lower) found.add("React Native")
        if ("libcocos2dcpp.so" in lower || "libcocos2dlua.so" in lower || "libcocos.so" in lower) found.add("Cocos2d")
        if ("libmonodroid.so" in lower || "libxamarin-app.so" in lower) found.add("Xamarin/.NET")
        if ("libgodot_android.so" in lower) found.add("Godot")
        if (lower.any { it.contains("pairip") }) found.add("PairIP")
        if (lower.any { it.contains("jiagu") }) found.add("360 Jiagu")
        if (lower.any { it.contains("dexhelper") || it.contains("secneo") }) found.add("SecNeo/Bangcle")
        return found
    }

    private val stealthNamePairs = listOf(
        StealthLibPair("libvkhelper.so", "libvkcfg.so"),
        StealthLibPair("libglesext.so", "libglescfg.so"),
        StealthLibPair("libaudiocfg.so", "libaudiodsp.so"),
        StealthLibPair("libshaderc.so", "libshadercfg.so"),
        StealthLibPair("libperfmon.so", "libperfcfg.so"),
        StealthLibPair("libnetcodec.so", "libnetcfg.so"),
        StealthLibPair("libmediaopt.so", "libmediacfg.so"),
        StealthLibPair("libimgproc.so", "libimgcfg.so")
    )

    /**
     * Picks an inconspicuous, app-context-aware `(gadgetLibName, scriptLibName)` pair that does not
     * collide with [existingLibs] and keeps `gadgetLibName <= 15 bytes` so `DT_SONAME` fits in-place.
     */
    fun generateStealthLibPair(existingLibs: Collection<String>): StealthLibPair {
        val lowerExisting = existingLibs.map { it.lowercase(Locale.US) }.toSet()
        val contextualCandidates = buildList {
            if ("libil2cpp.so" in lowerExisting || "libunity.so" in lowerExisting) {
                add(StealthLibPair("libunityext.so", "libunitycfg.so"))
                add(StealthLibPair("libil2ext.so", "libil2cfg.so"))
            }
            if ("libue4.so" in lowerExisting || "libunreal.so" in lowerExisting) {
                add(StealthLibPair("libuehelper.so", "libuecfg.so"))
            }
            if ("libflutter.so" in lowerExisting) {
                add(StealthLibPair("libskiaext.so", "libskiacfg.so"))
            }
            if ("libreactnativejni.so" in lowerExisting || "libhermes.so" in lowerExisting) {
                add(StealthLibPair("libjscorex.so", "libjscfg.so"))
            }
            if (lowerExisting.any { it.startsWith("libcocos") }) {
                add(StealthLibPair("libcchelper.so", "libcccfg.so"))
            }
            addAll(stealthNamePairs)
        }
        return contextualCandidates.shuffled().firstOrNull { pair ->
            pair.gadgetLibName.lowercase(Locale.US) !in lowerExisting &&
                pair.scriptLibName.lowercase(Locale.US) !in lowerExisting
        } ?: run {
            val tag = (100..999).random()
            StealthLibPair("libext$tag.so", "libcfg$tag.so")
        }
    }

    /**
     * Picks an inconspicuous, non-colliding `.so` name that fits within `frida-gadget.so` (15 bytes)
     * so `DT_SONAME` can be patched in-place without ELF relocation.
     */
    fun generateStealthLibName(existingLibs: Collection<String>): String =
        generateStealthLibPair(existingLibs).gadgetLibName

    /**
     * Combines multiple named JavaScript scripts into a single resilient standalone bundle where
     * each script is isolated in its own `try/catch` block.
     */
    fun bundleScripts(scripts: List<Pair<String, String>>): String {
        if (scripts.isEmpty()) return "console.log('[ReShift Gadget] Embedded script loaded');"
        if (scripts.size == 1) return scripts.first().second
        return buildString {
            appendLine("// === ReShift Multi-Script Bundle (${scripts.size} scripts) ===")
            scripts.forEachIndexed { idx, (name, content) ->
                val safeLabel = name.replace("'", "\\'")
                appendLine()
                appendLine("// --- [${idx + 1}/${scripts.size}] $name ---")
                appendLine("(function() {")
                appendLine("  try {")
                appendLine("    console.log('[ReShift Bundle] Loading [$safeLabel]...');")
                appendLine(content)
                appendLine("  } catch (e) {")
                appendLine("    console.error('[ReShift Bundle] Error in [$safeLabel]: ' + e);")
                appendLine("  }")
                appendLine("})();")
            }
        }
    }

    /**
     * Derives the Frida Gadget config filename corresponding to [gadgetLibName].
     * Frida Gadget looks for `<basename>.config.so` in the same directory (e.g.
     * `libfrida-gadget.so` -> `libfrida-gadget.config.so`).
     */
    fun configFileNameForGadget(gadgetLibName: String): String {
        val clean = sanitizeSoName(gadgetLibName)
        return clean.removeSuffix(".so") + ".config.so"
    }

    fun sanitizeSoName(raw: String, fallback: String = "libfrida-gadget.so"): String {
        val trimmed = raw.trim().replace(Regex("[^A-Za-z0-9._-]"), "")
        if (trimmed.isBlank()) return fallback
        val withPrefix = if (trimmed.startsWith("lib")) trimmed else "lib$trimmed"
        return if (withPrefix.endsWith(".so")) withPrefix else "$withPrefix.so"
    }

    fun buildGadgetConfigJson(config: ApkPatchConfig): String {
        val interaction = JsonObject()
        when (config.mode) {
            GadgetInteractionMode.LISTEN -> {
                interaction.addProperty("type", "listen")
                interaction.addProperty("address", config.listenAddress.ifBlank { "127.0.0.1" })
                interaction.addProperty("port", config.listenPort.coerceIn(1024, 65535))
                interaction.addProperty("on_port_conflict", config.onPortConflict.wireValue)
                interaction.addProperty("on_load", config.onLoad.wireValue)
            }
            GadgetInteractionMode.CONNECT -> {
                interaction.addProperty("type", "connect")
                interaction.addProperty("address", config.listenAddress.ifBlank { "127.0.0.1" })
                interaction.addProperty("port", config.listenPort.coerceIn(1024, 65535))
            }
            GadgetInteractionMode.SCRIPT -> {
                interaction.addProperty("type", "script")
                interaction.addProperty("path", sanitizeSoName(config.embeddedScriptName, "libfrida-script.so"))
                interaction.addProperty("on_change", "reload")
            }
            GadgetInteractionMode.SCRIPT_DIRECTORY -> {
                interaction.addProperty("type", "script-directory")
                interaction.addProperty(
                    "path",
                    config.scriptDirectoryPath.trim().ifBlank { "/data/local/tmp/frida_scripts" }
                )
                interaction.addProperty("on_change", "rescan")
            }
        }
        val root = JsonObject()
        root.add("interaction", interaction)
        if (config.runtime != GadgetRuntime.DEFAULT) {
            root.addProperty("runtime", config.runtime.wireValue)
        }
        return GsonBuilder().setPrettyPrinting().create().toJson(root)
    }

    /**
     * Verifies that [file] is a valid ELF binary matching Android [abi] (`arm64-v8a`, `armeabi-v7a`, `x86_64`, `x86`).
     */
    fun matchesElfAbi(file: File, abi: String): Boolean {
        if (!file.exists() || !file.isFile || file.length() < 64L) return false
        return runCatching {
            val header = ByteArray(20)
            file.inputStream().use { if (it.read(header) < 20) return@runCatching false }
            if (header[0] != 0x7F.toByte() || header[1] != 'E'.code.toByte() ||
                header[2] != 'L'.code.toByte() || header[3] != 'F'.code.toByte()
            ) return@runCatching false
            val isLittle = header[5].toInt() == 1
            val bb = ByteBuffer.wrap(header).order(if (isLittle) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN)
            val machine = bb.getShort(18).toInt() and 0xFFFF
            when (abi) {
                "arm64-v8a" -> machine == 183 // EM_AARCH64
                "armeabi-v7a" -> machine == 40 // EM_ARM
                "x86_64" -> machine == 62 // EM_X86_64
                "x86" -> machine == 3 // EM_386
                else -> true
            }
        }.getOrDefault(false)
    }

    fun abiToFridaArch(abi: String): String = when (abi) {
        "arm64-v8a" -> "arm64"
        "armeabi-v7a" -> "arm"
        "x86_64" -> "x86_64"
        "x86" -> "x86"
        else -> "arm64"
    }

    private const val MAX_RELEASE_SCAN_PAGES = 3
    private const val RELEASE_CACHE_TTL_MS = 10 * 60 * 1000L

    private data class CachedRelease(val fetchedAtMs: Long, val releaseJson: JsonObject)
    private val resolvedReleaseCache = java.util.concurrent.ConcurrentHashMap<String, CachedRelease>()

    data class ResolvedGadgetAsset(
        val tag: String,
        val fileName: String,
        val downloadUrl: String
    )

    suspend fun fetchLatestFridaVersion(githubRepo: String = "frida/frida"): String? = withContext(Dispatchers.IO) {
        fetchGitHubReleaseJson(githubRepo, requestedTag = null).first?.get("tag_name")?.asString
    }

    private fun cleanGitHubRepo(githubRepo: String): String =
        githubRepo.trim()
            .removePrefix("https://github.com/")
            .removePrefix("http://github.com/")
            .removePrefix("github.com/")
            .removeSuffix(".git")
            .trim('/')

    private fun fetchGitHubJson(apiUrl: String): Pair<com.google.gson.JsonElement?, Int> {
        return runCatching {
            val conn = (URL(apiUrl).openConnection() as HttpURLConnection).apply {
                setRequestProperty("User-Agent", "ReShift/1.3")
                setRequestProperty("Accept", "application/vnd.github+json")
                connectTimeout = 10000
                readTimeout = 15000
            }
            val code = conn.responseCode
            if (code == 200) {
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                JsonParser.parseString(body) to code
            } else {
                null to code
            }
        }.getOrElse { null to -1 }
    }

    private fun fetchGitHubReleaseJson(githubRepo: String, requestedTag: String?): Pair<JsonObject?, Int> {
        val cleanRepo = cleanGitHubRepo(githubRepo)
        if (requestedTag.isNullOrBlank()) {
            val (el, code) = fetchGitHubJson("https://api.github.com/repos/$cleanRepo/releases/latest")
            return (el?.takeIf { it.isJsonObject }?.asJsonObject) to code
        }
        val tag = requestedTag.trim()
        val (el, code) = fetchGitHubJson("https://api.github.com/repos/$cleanRepo/releases/tags/$tag")
        if (el != null && el.isJsonObject) return el.asJsonObject to code
        if (code == 404) {
            val altTag = if (tag.startsWith("v", ignoreCase = true)) tag.drop(1) else "v$tag"
            if (altTag.isNotBlank() && altTag != tag) {
                val (altEl, altCode) = fetchGitHubJson("https://api.github.com/repos/$cleanRepo/releases/tags/$altTag")
                if (altEl != null && altEl.isJsonObject) return altEl.asJsonObject to altCode
            }
        }
        return null to code
    }

    /**
     * Scans a list of GitHub release JSON objects and returns the first release that contains
     * a matching Android gadget asset for [abi]. This automatically skips empty CI releases
     * (common in `Ylarod/Florida` and `hzzheyang/strongR-frida-android`).
     */
    fun findFirstMatchingReleaseAsset(
        releases: List<JsonObject>,
        abi: String
    ): Pair<JsonObject, ResolvedGadgetAsset>? {
        for (release in releases) {
            if (release.get("draft")?.asBoolean == true) continue
            val matched = findMatchingGadgetAsset(release, abi) ?: continue
            val tag = release.get("tag_name")?.asString?.takeIf { it.isNotBlank() } ?: "latest"
            return release to ResolvedGadgetAsset(tag, matched.first, matched.second)
        }
        return null
    }

    /**
     * Matches an Android gadget asset (`frida-gadget`, `florida-gadget`, `hluda-gadget`,
     * `undetected-frida-gadget`, etc.) for [abi] inside a GitHub Release JSON payload,
     * supporting `.so.xz`, `.so.gz`, and `.so`.
     */
    fun findMatchingGadgetAsset(releaseJson: JsonObject, abi: String): Pair<String, String>? {
        val assets = releaseJson.getAsJsonArray("assets") ?: return null
        val archTokens = when (abi) {
            "arm64-v8a" -> listOf("android-arm64", "android_arm64", "arm64-v8a", "arm64")
            "armeabi-v7a" -> listOf("android-arm.", "android-arm-", "android_arm.", "android_arm-", "armeabi-v7a", "-arm.so", "_arm.so")
            "x86_64" -> listOf("android-x86_64", "android_x86_64", "x86_64")
            "x86" -> listOf("android-x86.", "android-x86-", "android_x86.", "android_x86-", "-x86.so", "_x86.so")
            else -> listOf(abiToFridaArch(abi))
        }
        val nonAndroidPlatforms = listOf("ios", "macos", "linux", "windows", "tvos", "watchos", "qnx", "prospero", "freebsd")

        val candidates = mutableListOf<Pair<String, String>>()
        for (el in assets) {
            val obj = el.asJsonObject
            val name = obj.get("name")?.asString ?: continue
            val url = obj.get("browser_download_url")?.asString ?: continue
            val lower = name.lowercase(Locale.US)
            if (!lower.contains("gadget")) continue
            val hasAndroidMarker = lower.contains("android") ||
                lower.contains("arm64-v8a") ||
                lower.contains("armeabi-v7a")
            if (!hasAndroidMarker) continue
            if (nonAndroidPlatforms.any { lower.contains(it) }) continue
            if (!(lower.endsWith(".so.xz") || lower.endsWith(".so.gz") || lower.endsWith(".so"))) continue
            if (abi == "armeabi-v7a" && lower.contains("arm64")) continue
            if (abi == "x86" && lower.contains("x86_64")) continue
            if (archTokens.any { token -> lower.contains(token) }) {
                candidates.add(name to url)
            }
        }
        // Prefer .so.xz > .so.gz > .so
        return candidates.firstOrNull { it.first.endsWith(".so.xz", true) }
            ?: candidates.firstOrNull { it.first.endsWith(".so.gz", true) }
            ?: candidates.firstOrNull()
    }

    private fun resolveGitHubGadgetAsset(
        repo: String,
        abi: String,
        requestedVersion: String?,
        sourcePreset: GadgetSourcePreset,
        onLog: (String) -> Unit
    ): ResolvedGadgetAsset? {
        val cleanRepo = cleanGitHubRepo(repo)
        val trimmedVersion = requestedVersion?.trim()?.takeIf { it.isNotBlank() }

        // 1. Check in-memory release cache for unversioned ("latest") lookups to avoid duplicate API hits across ABIs
        if (trimmedVersion == null) {
            val cached = resolvedReleaseCache[cleanRepo]
            if (cached != null && (System.currentTimeMillis() - cached.fetchedAtMs) < RELEASE_CACHE_TTL_MS) {
                val matched = findMatchingGadgetAsset(cached.releaseJson, abi)
                if (matched != null) {
                    val tag = cached.releaseJson.get("tag_name")?.asString ?: "latest"
                    return ResolvedGadgetAsset(tag, matched.first, matched.second)
                }
            }
        }

        // 2. Query /releases/latest (or /releases/tags/<version>)
        val (releaseJson, httpCode) = fetchGitHubReleaseJson(cleanRepo, trimmedVersion)
        if (releaseJson != null) {
            val matched = findMatchingGadgetAsset(releaseJson, abi)
            if (matched != null) {
                val tag = releaseJson.get("tag_name")?.asString ?: trimmedVersion ?: "latest"
                if (trimmedVersion == null) {
                    resolvedReleaseCache[cleanRepo] = CachedRelease(System.currentTimeMillis(), releaseJson)
                }
                return ResolvedGadgetAsset(tag, matched.first, matched.second)
            }
            if (trimmedVersion != null) {
                val assetCount = releaseJson.getAsJsonArray("assets")?.size() ?: 0
                onLog("WARNING: Release '$trimmedVersion' in $cleanRepo has no Android $abi gadget asset ($assetCount total assets).")
                return null
            }
            val latestTag = releaseJson.get("tag_name")?.asString ?: "latest"
            val assetCount = releaseJson.getAsJsonArray("assets")?.size() ?: 0
            onLog("Latest release '$latestTag' in $cleanRepo has no $abi gadget ($assetCount assets); scanning older releases...")
        } else if (httpCode == 403) {
            onLog("WARNING: GitHub API rate limit reached (HTTP 403) while querying $cleanRepo.")
        } else if (httpCode == 404 && trimmedVersion == null) {
            onLog("No /releases/latest in $cleanRepo (HTTP 404); scanning releases list...")
        } else if (httpCode != 200) {
            onLog("WARNING: GitHub API returned HTTP $httpCode for $cleanRepo.")
        }

        // 3. For unversioned lookups, scan paginated /releases to skip empty CI releases (e.g. Florida, StrongR)
        if (trimmedVersion == null && httpCode != 403) {
            for (page in 1..MAX_RELEASE_SCAN_PAGES) {
                val (el, listCode) = fetchGitHubJson(
                    "https://api.github.com/repos/$cleanRepo/releases?per_page=100&page=$page"
                )
                if (listCode == 403) {
                    onLog("WARNING: GitHub API rate limit reached (HTTP 403) on page $page.")
                    break
                }
                val arr = el?.takeIf { it.isJsonArray }?.asJsonArray ?: break
                if (arr.size() == 0) break

                val releaseObjects = arr.mapNotNull { it.takeIf { item -> item.isJsonObject }?.asJsonObject }
                val found = findFirstMatchingReleaseAsset(releaseObjects, abi)
                if (found != null) {
                    resolvedReleaseCache[cleanRepo] = CachedRelease(System.currentTimeMillis(), found.first)
                    return found.second
                }
                if (arr.size() < 100) break
            }
        }

        // 4. Direct release URL fallback (works even when GitHub API is rate-limited or offline on API endpoint)
        val fallback = sourcePreset.buildDirectFallbackAsset(abi, versionOverride = trimmedVersion)
        if (fallback != null && cleanRepo.equals(sourcePreset.githubRepo, ignoreCase = true)) {
            onLog("Using direct release fallback for $cleanRepo (${fallback.first}): ${fallback.second}")
            return ResolvedGadgetAsset(fallback.first, fallback.second, fallback.third)
        }

        return null
    }

    /**
     * Resolves an ABI-verified `frida-gadget.so` for [abi] using:
     * 1. User-provided [customFile]
     * 2. Source- & version-scoped local app cache (`filesDir/frida_gadgets/<source>/<version>/<abi>/libfrida-gadget.so`)
     * 3. Existing installed ReShift system gadget (only when using Official Frida without a pinned version)
     * 4. Automatic GitHub Releases (Official, Undetected Frida, Florida, StrongR, Custom Repo) or Direct URL download
     *    with automatic empty-release skipping and pure-JVM XZ / GZIP / raw `.so` handling.
     */
    suspend fun resolveOrDownloadGadgetForAbi(
        context: Context,
        abi: String,
        requestedVersion: String?,
        customFile: File? = null,
        sourcePreset: GadgetSourcePreset = GadgetSourcePreset.OFFICIAL,
        customRepoOrUrl: String? = null,
        onLog: (String) -> Unit
    ): File? = withContext(Dispatchers.IO) {
        if (customFile != null && customFile.exists()) {
            if (matchesElfAbi(customFile, abi)) {
                onLog("Using custom gadget for $abi: ${customFile.name}")
                return@withContext customFile
            } else {
                onLog("WARNING: Custom gadget '${customFile.name}' does not match ABI $abi — checking cache/download.")
            }
        }

        val trimmedCustom = customRepoOrUrl?.trim().orEmpty()
        val isDirectUrl = sourcePreset == GadgetSourcePreset.CUSTOM &&
            (trimmedCustom.startsWith("http://", true) || trimmedCustom.startsWith("https://", true))
        val effectiveRepo = when {
            isDirectUrl -> null
            sourcePreset == GadgetSourcePreset.CUSTOM -> trimmedCustom.ifBlank { "frida/frida" }
            else -> sourcePreset.githubRepo ?: "frida/frida"
        }

        val sourceCacheKey = when {
            isDirectUrl -> "url_${trimmedCustom.hashCode().toUInt().toString(16)}"
            sourcePreset == GadgetSourcePreset.CUSTOM ->
                "repo_${effectiveRepo.orEmpty().replace(Regex("[^A-Za-z0-9._-]"), "_")}"
            else -> sourcePreset.id
        }
        val versionCacheKey = requestedVersion?.trim()?.takeIf { it.isNotBlank() }
            ?.replace(Regex("[^A-Za-z0-9._-]"), "_")
            ?: "latest"

        val cacheDir = File(context.filesDir, "frida_gadgets/$sourceCacheKey/$versionCacheKey/$abi").apply { mkdirs() }
        val cachedGadget = File(cacheDir, "libfrida-gadget.so")
        if (cachedGadget.exists() && matchesElfAbi(cachedGadget, abi)) {
            onLog("Using cached ${sourcePreset.label} gadget ($versionCacheKey / $abi, ${cachedGadget.length() / (1024 * 1024)} MB)")
            return@withContext cachedGadget
        }

        // Only fall back to system gadget when using Official Frida latest
        if (sourcePreset == GadgetSourcePreset.OFFICIAL && requestedVersion.isNullOrBlank()) {
            val systemCandidates = listOf(
                "/data/adb/reshift/frida-gadget.so",
                "/data/local/tmp/frida-gadget.so"
            )
            for (sysPath in systemCandidates) {
                val direct = File(sysPath)
                if (direct.exists() && direct.canRead() && matchesElfAbi(direct, abi)) {
                    onLog("Found existing system gadget for $abi at $sysPath")
                    return@withContext direct
                }
                val tmpCopy = File(cacheDir, "sys_probe.so")
                val cpRes = ShellExecutor.execute("cp -f $sysPath ${tmpCopy.absolutePath} && chmod 0644 ${tmpCopy.absolutePath}", useRoot = true)
                if (cpRes.isSuccess && tmpCopy.exists() && matchesElfAbi(tmpCopy, abi)) {
                    tmpCopy.renameTo(cachedGadget)
                    onLog("Imported system gadget for $abi from $sysPath")
                    return@withContext cachedGadget
                }
                tmpCopy.delete()
            }
        }

        val downloadUrl: String
        val downloadFileName: String

        if (isDirectUrl) {
            downloadUrl = trimmedCustom
            downloadFileName = trimmedCustom.substringAfterLast('/').substringBefore('?')
                .ifBlank { "custom-gadget-$abi.so" }
            onLog("Downloading custom gadget URL ($abi): $downloadFileName...")
        } else {
            val repo = effectiveRepo ?: "frida/frida"
            onLog("Querying GitHub releases for $repo (${requestedVersion?.takeIf { it.isNotBlank() } ?: "latest"})...")
            val resolved = resolveGitHubGadgetAsset(repo, abi, requestedVersion, sourcePreset, onLog)
                ?: run {
                    onLog("ERROR: No matching Android $abi gadget asset found in GitHub repo '$repo'.")
                    return@withContext null
                }
            downloadFileName = resolved.fileName
            downloadUrl = resolved.downloadUrl
            onLog("Resolved $repo (${resolved.tag}) asset: $downloadFileName")
        }

        val downloadedFile = File(cacheDir, downloadFileName.replace(Regex("[^A-Za-z0-9._-]"), "_"))
        val rawSoFile = File(cacheDir, "decoded_${System.nanoTime()}.so")

        onLog("Downloading $downloadFileName...")
        val downloaded = runCatching {
            val conn = (URL(downloadUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "ReShift/1.3")
                connectTimeout = 15000
                readTimeout = 90000
            }
            if (conn.responseCode !in 200..299) {
                onLog("ERROR: HTTP ${conn.responseCode} downloading $downloadFileName")
                return@runCatching false
            }
            conn.inputStream.use { input ->
                BufferedOutputStream(FileOutputStream(downloadedFile), STREAM_BUFFER_SIZE).use { output ->
                    input.copyTo(output, bufferSize = STREAM_BUFFER_SIZE)
                }
            }
            downloadedFile.exists() && downloadedFile.length() > 100_000L
        }.getOrElse { e ->
            onLog("ERROR: Download failed: ${e.message}")
            false
        }

        if (!downloaded) {
            downloadedFile.delete()
            return@withContext null
        }

        val lowerName = downloadFileName.lowercase(Locale.US)
        val decompressOk = runCatching {
            when {
                lowerName.endsWith(".xz") -> {
                    onLog("Decompressing $downloadFileName (pure-JVM XZ)...")
                    decompressXzFile(downloadedFile, rawSoFile)
                    true
                }
                lowerName.endsWith(".gz") -> {
                    onLog("Decompressing $downloadFileName (pure-JVM GZIP)...")
                    decompressGzipFile(downloadedFile, rawSoFile)
                    true
                }
                else -> {
                    downloadedFile.renameTo(rawSoFile)
                }
            }
            rawSoFile.exists() && rawSoFile.length() > 100_000L
        }.getOrElse { e ->
            onLog("ERROR: Decompression failed: ${e.message ?: e::class.java.simpleName}")
            false
        }

        if (!decompressOk || !rawSoFile.exists() || !matchesElfAbi(rawSoFile, abi)) {
            onLog("ERROR: Downloaded gadget failed ELF ABI verification for $abi.")
            downloadedFile.delete()
            rawSoFile.delete()
            return@withContext null
        }

        if (cachedGadget.exists()) cachedGadget.delete()
        rawSoFile.renameTo(cachedGadget)
        if (downloadedFile.exists()) downloadedFile.delete()
        onLog("Cached ${sourcePreset.label} gadget ($abi): ${cachedGadget.length() / (1024 * 1024)} MB")
        cachedGadget
    }

    /**
     * Pure-JVM streaming XZ decompression via `org.tukaani:xz` (zero root / shell / busybox dependency).
     */
    fun decompressXzFile(xzFile: File, outputFile: File) {
        require(xzFile.exists() && xzFile.isFile) { "XZ file does not exist: ${xzFile.absolutePath}" }
        outputFile.parentFile?.mkdirs()
        BufferedInputStream(FileInputStream(xzFile), STREAM_BUFFER_SIZE).use { bis ->
            XZInputStream(bis).use { xzis ->
                BufferedOutputStream(FileOutputStream(outputFile), STREAM_BUFFER_SIZE).use { bos ->
                    val buffer = ByteArray(STREAM_BUFFER_SIZE)
                    while (true) {
                        val read = xzis.read(buffer)
                        if (read <= 0) break
                        bos.write(buffer, 0, read)
                    }
                }
            }
        }
    }

    /**
     * Pure-JVM streaming GZIP decompression for custom Frida builds distributed as `.so.gz`.
     */
    fun decompressGzipFile(gzFile: File, outputFile: File) {
        require(gzFile.exists() && gzFile.isFile) { "GZIP file does not exist: ${gzFile.absolutePath}" }
        outputFile.parentFile?.mkdirs()
        BufferedInputStream(FileInputStream(gzFile), STREAM_BUFFER_SIZE).use { bis ->
            GZIPInputStream(bis, STREAM_BUFFER_SIZE).use { gzis ->
                BufferedOutputStream(FileOutputStream(outputFile), STREAM_BUFFER_SIZE).use { bos ->
                    val buffer = ByteArray(STREAM_BUFFER_SIZE)
                    while (true) {
                        val read = gzis.read(buffer)
                        if (read <= 0) break
                        bos.write(buffer, 0, read)
                    }
                }
            }
        }
    }

    /**
     * Patches [config.inputApk] by injecting `DT_NEEDED` into [config.targetSoName], embedding the
     * Frida Gadget + JSON config (+ optional JS script) with 4KB page alignment, and signing the
     * resulting APK with APK Signature Scheme v1 + v2 + v3.
     */
    fun patchApk(
        config: ApkPatchConfig,
        gadgetFilesByAbi: Map<String, File>,
        keystoreFile: File,
        onProgress: (Float, String) -> Unit = { _, _ -> }
    ): ApkPatchOutcome {
        require(config.inputApk.exists() && config.inputApk.isFile) { "Input APK not found" }
        require(config.targetAbis.isNotEmpty()) { "At least one ABI must be selected" }
        val isDexMode = config.injectionMethod == GadgetInjectionMethod.DEX_CONTENT_PROVIDER
        if (!isDexMode) {
            require(config.targetSoName.isNotBlank()) { "Target .so library name is required" }
        }

        val gadgetLibName = sanitizeSoName(config.gadgetLibName, "libfrida-gadget.so")
        val configLibName = configFileNameForGadget(gadgetLibName)
        val scriptLibName = sanitizeSoName(config.embeddedScriptName, "libfrida-script.so")
        val configJsonBytes = buildGadgetConfigJson(config).toByteArray(Charsets.UTF_8)
        val scriptBytes = if (config.mode == GadgetInteractionMode.SCRIPT) {
            (config.embeddedScriptContent?.takeIf { it.isNotBlank() }
                ?: "console.log('[ReShift Gadget] Embedded script loaded');").toByteArray(Charsets.UTF_8)
        } else null

        val effectiveManifestOptions = if (isDexMode) {
            val authPrefix = config.packageNameForProvider
                ?.trim()
                ?.takeIf { it.isNotBlank() }
                ?: "ox.reshift.app.${System.currentTimeMillis() % 100000}"
            config.manifestOptions.copy(
                injectProviderClassName = DexGadgetLoaderGenerator.PROVIDER_CLASS_NAME,
                injectProviderAuthority = "$authPrefix.reshift.gadgetinit"
            )
        } else {
            config.manifestOptions
        }

        val strategies = LinkedHashMap<String, ElfDtNeededPatcher.PatchStrategy>()
        val patchedAbis = mutableListOf<String>()
        val sonamePatchedAbis = mutableListOf<String>()
        var manifestPatched = false
        var injectedDexName: String? = null

        // Map of exact ZIP entry path -> replacement bytes (for target .so files)
        val targetEntryPaths = if (isDexMode) emptyMap()
        else config.targetAbis.associateWith { abi -> "lib/$abi/${config.targetSoName}" }
        val gadgetPathsToReplace = config.targetAbis.flatMap { abi ->
            buildList {
                add("lib/$abi/$gadgetLibName")
                add("lib/$abi/$configLibName")
                if (scriptBytes != null) add("lib/$abi/$scriptLibName")
            }
        }.toSet()

        val tempUnsignedApk = File(
            config.outputApk.parentFile ?: config.inputApk.parentFile,
            "${config.outputApk.name}.unsigned.${System.nanoTime()}.apk"
        )
        tempUnsignedApk.parentFile?.mkdirs()

        val tempSonameFiles = mutableListOf<File>()
        try {
            onProgress(
                0.10f,
                if (isDexMode) "Opening APK & injecting DEX ContentProvider loader..."
                else "Opening APK & patching native ELF libraries..."
            )
            ZipFile(config.inputApk).use { inZip ->
                val allEntries = inZip.entries().toList()
                val totalEntries = allEntries.size.coerceAtLeast(1)

                val nextDexName = if (isDexMode) findNextClassesDexName(allEntries.map { it.name }) else null

                CountingOutputStream(BufferedOutputStream(FileOutputStream(tempUnsignedApk), 128 * 1024)).use { counter ->
                    ZipOutputStream(counter).use { zos ->
                        zos.setLevel(6)

                        for ((idx, entry) in allEntries.withIndex()) {
                            val name = entry.name
                            // 1. Strip old APK signatures (META-INF/*.SF, *.RSA, *.DSA, *.EC, MANIFEST.MF)
                            if (isSignatureEntry(name)) continue
                            // 2. Skip entries we are going to inject freshly below
                            if (name in gadgetPathsToReplace) continue

                            if (name == "AndroidManifest.xml" && effectiveManifestOptions.hasAnyPatch) {
                                val rawManifest = inZip.getInputStream(entry).use { it.readBytes() }
                                val mRes = runCatching {
                                    AxmlManifestPatcher.patchManifest(rawManifest, effectiveManifestOptions)
                                }.getOrNull()
                                if (mRes != null && mRes.wasModified) {
                                    manifestPatched = true
                                    val changes = buildList {
                                        if (mRes.addedInternetPermission) add("+INTERNET")
                                        if (mRes.setDebuggable) add("debuggable=true")
                                        if (mRes.setExtractNativeLibs) add("extractNativeLibs=true")
                                        if (mRes.injectedProvider) add("+GadgetInitProvider")
                                    }.joinToString(", ")
                                    onProgress(0.14f, "Patched AndroidManifest.xml ($changes)")
                                    val outEntry = ZipEntry(name).apply { method = ZipEntry.DEFLATED }
                                    zos.putNextEntry(outEntry)
                                    zos.write(mRes.patchedBytes)
                                    zos.closeEntry()
                                    continue
                                }
                            }

                            val matchedAbi = targetEntryPaths.entries.firstOrNull { it.value == name }?.key
                            if (matchedAbi != null) {
                                val rawElf = inZip.getInputStream(entry).use { it.readBytes() }
                                val patchRes = ElfDtNeededPatcher.injectNeededLibrary(
                                    elfBytes = rawElf,
                                    libName = gadgetLibName,
                                    prepend = config.prependDtNeeded
                                )
                                strategies[matchedAbi] = patchRes.strategy
                                patchedAbis.add(matchedAbi)
                                onProgress(
                                    0.15f + 0.45f * (idx.toFloat() / totalEntries),
                                    "Patched $name (${patchRes.strategy.name}${if (config.prependDtNeeded) ", PREPEND" else ""})"
                                )
                                writeStoredAlignedBytes(zos, counter, name, patchRes.patchedBytes, alignment = 16384)
                                continue
                            }

                            copyEntryStreaming(inZip, entry, zos, counter)
                        }

                        // 2b. In DEX ContentProvider mode, inject generated classesN.dex and embed gadget for all selected ABIs
                        if (isDexMode && nextDexName != null) {
                            val dexBytes = DexGadgetLoaderGenerator.generateProviderDex(gadgetLibName)
                            onProgress(0.62f, "Injecting $nextDexName (${DexGadgetLoaderGenerator.PROVIDER_CLASS_NAME})...")
                            val dexEntry = ZipEntry(nextDexName).apply { method = ZipEntry.DEFLATED }
                            zos.putNextEntry(dexEntry)
                            zos.write(dexBytes)
                            zos.closeEntry()
                            injectedDexName = nextDexName
                            patchedAbis.addAll(config.targetAbis)
                        }

                        // 3. Embed Frida Gadget + Config (+ optional JS script) per patched ABI via streaming (zero full-file RAM load)
                        for (abi in patchedAbis) {
                            val rawGadgetFile = gadgetFilesByAbi[abi]
                                ?: throw IllegalStateException("Missing Frida Gadget binary for ABI $abi")
                            var gadgetToEmbed = rawGadgetFile
                            if (config.patchGadgetSoname && gadgetLibName != "libfrida-gadget.so") {
                                val tmpSoname = File(
                                    tempUnsignedApk.parentFile,
                                    "soname_${abi}_${System.nanoTime()}.so"
                                )
                                if (ElfDtNeededPatcher.patchSonameFileInPlace(rawGadgetFile, tmpSoname, gadgetLibName)) {
                                    tempSonameFiles.add(tmpSoname)
                                    gadgetToEmbed = tmpSoname
                                    sonamePatchedAbis.add(abi)
                                    onProgress(0.70f, "Patched gadget DT_SONAME -> $gadgetLibName ($abi)")
                                } else {
                                    tmpSoname.delete()
                                }
                            }
                            onProgress(0.72f, "Embedding $gadgetLibName ($abi, ${gadgetToEmbed.length() / (1024 * 1024)} MB)...")
                            writeStoredAlignedFile(zos, counter, "lib/$abi/$gadgetLibName", gadgetToEmbed, alignment = 16384)
                            writeStoredAlignedBytes(zos, counter, "lib/$abi/$configLibName", configJsonBytes, alignment = 4096)
                            if (scriptBytes != null) {
                                writeStoredAlignedBytes(zos, counter, "lib/$abi/$scriptLibName", scriptBytes, alignment = 4096)
                            }
                        }
                    }
                }
            }

            if (patchedAbis.isEmpty()) {
                throw IllegalStateException("Target library '${config.targetSoName}' was not found in selected ABIs: ${config.targetAbis}")
            }

            // 4. Sign with APK Signature Scheme v1/v2/v3 (Android v2 spec: APK Signing Block 0x7109871a)
            val opts = config.signingOptions
            val schemeDesc = buildList {
                if (opts.v1Enabled) add("v1")
                if (opts.v2Enabled) add("v2")
                if (opts.v3Enabled) add("v3")
            }.joinToString("+")
            onProgress(0.84f, "Signing APK ($schemeDesc via apksig)...")
            ApkSignerHelper.signApk(
                inputApk = tempUnsignedApk,
                outputApk = config.outputApk,
                keystoreFile = keystoreFile,
                options = opts
            )

            // 5. Mandatory post-sign verification (APK Signing Block + 1 MB chunk-tree digests + rollback protection)
            onProgress(0.93f, "Verifying APK Signature Scheme v2/v3 integrity...")
            val sigReport = ApkSignerHelper.verifyApkSignature(
                apkFile = config.outputApk,
                minCheckedSdk = opts.minSdkVersion
            )
            if (!sigReport.isVerified) {
                throw IllegalStateException("Post-sign APK verification failed: ${sigReport.errors.joinToString("; ")}")
            }
            if (opts.v2Enabled && !sigReport.v2Verified) {
                throw IllegalStateException("APK Signature Scheme v2 (0x7109871a) failed verification!")
            }

            onProgress(1.0f, "Patched, signed & verified (${sigReport.formatSchemeSummary()}): ${config.outputApk.name}")

            return ApkPatchOutcome(
                outputApk = config.outputApk,
                patchedAbis = patchedAbis,
                targetSoName = if (isDexMode) (injectedDexName ?: "classesN.dex") else config.targetSoName,
                gadgetLibName = gadgetLibName,
                configEntryName = configLibName,
                elfStrategyByAbi = strategies,
                outputSizeBytes = config.outputApk.length(),
                signatureReport = sigReport,
                installApkFiles = listOf(config.outputApk),
                manifestPatched = manifestPatched,
                sonamePatchedAbis = sonamePatchedAbis,
                injectionMethod = config.injectionMethod,
                injectedDexEntryName = injectedDexName
            )
        } finally {
            runCatching { if (tempUnsignedApk.exists()) tempUnsignedApk.delete() }
            tempSonameFiles.forEach { f -> runCatching { if (f.exists()) f.delete() } }
        }
    }

    private fun findNextClassesDexName(existingEntries: Collection<String>): String {
        val set = existingEntries.toSet()
        if ("classes.dex" !in set) return "classes.dex"
        var idx = 2
        while ("classes$idx.dex" in set) idx++
        return "classes$idx.dex"
    }

    /**
     * Re-signs an unmodified companion split APK with [keystoreFile] using streaming ZIP copy
     * (strips old `META-INF/` signature files and preserves 16KB/4-byte alignment) so all splits
     * in a bundle share the exact same signing certificate.
     */
    fun resignApk(
        inputApk: File,
        outputApk: File,
        keystoreFile: File,
        options: ApkSigningOptions = ApkSigningOptions(),
        manifestOptions: ManifestPatchOptions = ManifestPatchOptions()
    ): Pair<ApkSignatureReport, Boolean> {
        require(inputApk.exists() && inputApk.isFile) { "Input split APK not found: ${inputApk.absolutePath}" }
        val tempUnsigned = File(
            outputApk.parentFile ?: inputApk.parentFile,
            "${outputApk.name}.resign.${System.nanoTime()}.apk"
        )
        tempUnsigned.parentFile?.mkdirs()

        var manifestWasPatched = false
        try {
            ZipFile(inputApk).use { inZip ->
                val allEntries = inZip.entries().toList()
                FileOutputStream(tempUnsigned).use { fos ->
                    val counter = CountingOutputStream(BufferedOutputStream(fos, STREAM_BUFFER_SIZE))
                    ZipOutputStream(counter).use { zos ->
                        for (entry in allEntries) {
                            if (entry.isDirectory) continue
                            if (isSignatureEntry(entry.name)) continue
                            if (entry.name == "AndroidManifest.xml" && manifestOptions.hasAnyPatch) {
                                val rawManifest = inZip.getInputStream(entry).use { it.readBytes() }
                                val mRes = runCatching {
                                    AxmlManifestPatcher.patchManifest(rawManifest, manifestOptions)
                                }.getOrNull()
                                if (mRes != null && mRes.wasModified) {
                                    manifestWasPatched = true
                                    val outEntry = ZipEntry(entry.name).apply { method = ZipEntry.DEFLATED }
                                    zos.putNextEntry(outEntry)
                                    zos.write(mRes.patchedBytes)
                                    zos.closeEntry()
                                    continue
                                }
                            }
                            copyEntryStreaming(inZip, entry, zos, counter)
                        }
                    }
                }
            }

            ApkSignerHelper.signApk(
                inputApk = tempUnsigned,
                outputApk = outputApk,
                keystoreFile = keystoreFile,
                options = options
            )

            val report = ApkSignerHelper.verifyApkSignature(
                apkFile = outputApk,
                minCheckedSdk = options.minSdkVersion
            )
            if (!report.isVerified) {
                throw IllegalStateException(
                    "Split APK verification failed for '${outputApk.name}': ${report.errors.joinToString("; ")}"
                )
            }
            return report to manifestWasPatched
        } finally {
            runCatching { if (tempUnsigned.exists()) tempUnsigned.delete() }
        }
    }

    /**
     * End-to-end Split-APK / `.apks` / `.xapk` bundle patcher:
     * - Patches every APK in `allInputApks` that contains `lib/<abi>/<targetSoName>` for the selected ABIs
     * - Re-signs all remaining companion splits with the exact same [keystoreFile] (applying manifest
     *   patches to `baseApk` when requested)
     * - Packages all signed APKs into a shareable `.apks` archive ([bundleOutputArchive]) while keeping
     *   the individual signed `.apk` files in [outputDir] ready for `PackageInstaller.Session` multi-APK install.
     */
    fun patchApkBundle(
        baseApk: File,
        splitApks: List<File>,
        outputDir: File,
        bundleOutputArchive: File,
        config: ApkPatchConfig,
        gadgetFilesByAbi: Map<String, File>,
        keystoreFile: File,
        obbFiles: List<File> = emptyList(),
        packageName: String? = null,
        appLabel: String? = null,
        xapkManifest: XapkManifestInfo? = null,
        outputAsXapk: Boolean = false,
        onProgress: (Float, String) -> Unit = { _, _ -> }
    ): ApkPatchOutcome {
        val allInputs = listOf(baseApk) + splitApks.filter { it.exists() && it.isFile && it != baseApk }
        val validObbs = obbFiles.filter { it.exists() && it.isFile }
        val buildXapk = outputAsXapk || bundleOutputArchive.name.endsWith(".xapk", ignoreCase = true) || validObbs.isNotEmpty()
        if (allInputs.size == 1 && !buildXapk) {
            return patchApk(config, gadgetFilesByAbi, keystoreFile, onProgress)
        }

        if (outputDir.exists()) outputDir.deleteRecursively()
        outputDir.mkdirs()

        val signedApks = mutableListOf<File>()
        val allPatchedAbis = mutableListOf<String>()
        val allSonamePatchedAbis = mutableListOf<String>()
        val allStrategies = LinkedHashMap<String, ElfDtNeededPatcher.PatchStrategy>()
        var primarySigReport: ApkSignatureReport? = null
        var resignedCount = 0
        var anyManifestPatched = false
        var injectedDexName: String? = null
        val isDexMode = config.injectionMethod == GadgetInjectionMethod.DEX_CONTENT_PROVIDER

        val gadgetLibName = sanitizeSoName(config.gadgetLibName, "libfrida-gadget.so")
        val configLibName = configFileNameForGadget(gadgetLibName)
        val totalParts = allInputs.size

        allInputs.forEachIndexed { idx, inputApk ->
            val partBaseProgress = idx.toFloat() / (totalParts + 1)
            val partSpan = 1.0f / (totalParts + 1)
            val isBase = (inputApk == baseApk)

            // Determine which selected ABIs to patch inside this specific split APK
            val matchingAbisInSplit = LinkedHashSet<String>()
            if (isDexMode) {
                if (isBase) matchingAbisInSplit.addAll(config.targetAbis)
            } else {
                ZipFile(inputApk).use { z ->
                    for (abi in config.targetAbis) {
                        if (z.getEntry("lib/$abi/${config.targetSoName}") != null) {
                            matchingAbisInSplit.add(abi)
                        }
                    }
                }
            }

            val outApk = File(outputDir, inputApk.name)
            if (matchingAbisInSplit.isNotEmpty()) {
                onProgress(
                    partBaseProgress,
                    "[${idx + 1}/$totalParts] Patching split ${inputApk.name} (${matchingAbisInSplit.joinToString()})..."
                )
                val splitConfig = config.copy(
                    inputApk = inputApk,
                    outputApk = outApk,
                    targetAbis = matchingAbisInSplit,
                    manifestOptions = if (isBase) config.manifestOptions else ManifestPatchOptions()
                )
                val subOutcome = patchApk(
                    config = splitConfig,
                    gadgetFilesByAbi = gadgetFilesByAbi,
                    keystoreFile = keystoreFile,
                    onProgress = { subPct, subMsg ->
                        onProgress(partBaseProgress + subPct * partSpan, "[${inputApk.name}] $subMsg")
                    }
                )
                allPatchedAbis.addAll(subOutcome.patchedAbis)
                allSonamePatchedAbis.addAll(subOutcome.sonamePatchedAbis)
                allStrategies.putAll(subOutcome.elfStrategyByAbi)
                if (subOutcome.manifestPatched) anyManifestPatched = true
                if (subOutcome.injectedDexEntryName != null) injectedDexName = subOutcome.injectedDexEntryName
                if (primarySigReport == null || isBase) primarySigReport = subOutcome.signatureReport
                signedApks.add(outApk)
            } else {
                onProgress(
                    partBaseProgress,
                    "[${idx + 1}/$totalParts] Re-signing companion split ${inputApk.name}..."
                )
                val (sigReport, patchedManifest) = resignApk(
                    inputApk = inputApk,
                    outputApk = outApk,
                    keystoreFile = keystoreFile,
                    options = config.signingOptions,
                    manifestOptions = if (isBase) config.manifestOptions else ManifestPatchOptions()
                )
                if (patchedManifest) anyManifestPatched = true
                if (isBase) {
                    primarySigReport = sigReport
                }
                resignedCount++
                signedApks.add(outApk)
            }
        }

        if (allPatchedAbis.isEmpty()) {
            throw IllegalStateException(
                "Target library '${config.targetSoName}' was not found in any split APK for ABIs: ${config.targetAbis}"
            )
        }

        if (buildXapk) {
            val resolvedPkg = packageName?.takeIf { it.isNotBlank() }
                ?: xapkManifest?.packageName
                ?: baseApk.nameWithoutExtension
            onProgress(
                0.92f,
                "Packaging .XAPK (${signedApks.size} APK(s) + ${validObbs.size} OBB(s)) into ${bundleOutputArchive.name}..."
            )
            packageXapkArchive(
                outputXapk = bundleOutputArchive,
                signedApks = signedApks,
                obbFiles = validObbs,
                packageName = resolvedPkg,
                appLabel = appLabel,
                xapkManifest = xapkManifest
            )
        } else {
            // Package all signed split APKs into a single shareable .apks bundle (STORED, streaming)
            onProgress(0.92f, "Packaging ${signedApks.size} signed APKs into ${bundleOutputArchive.name}...")
            bundleOutputArchive.parentFile?.mkdirs()
            if (bundleOutputArchive.exists()) bundleOutputArchive.delete()

            FileOutputStream(bundleOutputArchive).use { fos ->
                val counter = CountingOutputStream(BufferedOutputStream(fos, STREAM_BUFFER_SIZE))
                ZipOutputStream(counter).use { zos ->
                    for (apk in signedApks) {
                        writeStoredAlignedFile(zos, counter, apk.name, apk, alignment = 4)
                    }
                }
            }
        }

        val totalInstalledSize = signedApks.sumOf { it.length() } + validObbs.sumOf { it.length() }
        onProgress(
            1.0f,
            if (buildXapk) {
                "Patched & signed .XAPK (${signedApks.size} APK(s), ${validObbs.size} OBB(s), ${totalInstalledSize / (1024 * 1024)} MB)"
            } else {
                "Patched & signed Split-APK bundle (${signedApks.size} APKs, ${totalInstalledSize / (1024 * 1024)} MB)"
            }
        )

        return ApkPatchOutcome(
            outputApk = bundleOutputArchive,
            patchedAbis = allPatchedAbis.distinct(),
            targetSoName = if (isDexMode) (injectedDexName ?: "classesN.dex") else config.targetSoName,
            gadgetLibName = gadgetLibName,
            configEntryName = configLibName,
            elfStrategyByAbi = allStrategies,
            outputSizeBytes = bundleOutputArchive.length(),
            signatureReport = primarySigReport,
            installApkFiles = signedApks,
            bundleArchiveFile = bundleOutputArchive,
            resignedSplitCount = resignedCount,
            manifestPatched = anyManifestPatched,
            sonamePatchedAbis = allSonamePatchedAbis.distinct(),
            injectionMethod = config.injectionMethod,
            injectedDexEntryName = injectedDexName,
            isXapkBundle = buildXapk,
            packagedObbCount = validObbs.size
        )
    }

    private fun copyEntryStreaming(
        inZip: ZipFile,
        entry: ZipEntry,
        zos: ZipOutputStream,
        counter: CountingOutputStream
    ) {
        val name = entry.name
        val isUncompressedSo = name.startsWith("lib/") && name.endsWith(".so") && entry.method == ZipEntry.STORED
        val isResourcesArsc = name == "resources.arsc"

        when {
            isUncompressedSo -> {
                writeStoredAlignedFromZipEntry(inZip, entry, zos, counter, alignment = 16384)
            }
            isResourcesArsc -> {
                writeStoredAlignedFromZipEntry(inZip, entry, zos, counter, alignment = 4)
            }
            entry.method == ZipEntry.STORED -> {
                writeStoredAlignedFromZipEntry(inZip, entry, zos, counter, alignment = 4)
            }
            else -> {
                val outEntry = ZipEntry(name).apply {
                    method = ZipEntry.DEFLATED
                }
                zos.putNextEntry(outEntry)
                inZip.getInputStream(entry).use { it.copyTo(zos, bufferSize = STREAM_BUFFER_SIZE) }
                zos.closeEntry()
            }
        }
    }

    private fun writeStoredAlignedFromZipEntry(
        inZip: ZipFile,
        entry: ZipEntry,
        zos: ZipOutputStream,
        counter: CountingOutputStream,
        alignment: Int
    ) {
        val size: Long
        val crc: Long
        if (entry.size >= 0L && entry.crc >= 0L) {
            size = entry.size
            crc = entry.crc
        } else {
            val computed = inZip.getInputStream(entry).use { computeStreamCrc32AndSize(it) }
            size = computed.first
            crc = computed.second
        }
        writeStoredAlignedFromStream(
            zos = zos,
            counter = counter,
            name = entry.name,
            size = size,
            crc = crc,
            alignment = alignment
        ) {
            inZip.getInputStream(entry)
        }
    }

    private fun isSignatureEntry(name: String): Boolean {
        val upper = name.uppercase(Locale.US)
        if (!upper.startsWith("META-INF/")) return false
        return upper == "META-INF/MANIFEST.MF" ||
            upper.endsWith(".SF") ||
            upper.endsWith(".RSA") ||
            upper.endsWith(".DSA") ||
            upper.endsWith(".EC") ||
            upper.startsWith("META-INF/SIG-")
    }

    private fun computeFileCrc32(file: File): Long {
        FileInputStream(file).use { fis ->
            return computeStreamCrc32AndSize(fis).second
        }
    }

    private fun computeStreamCrc32AndSize(input: InputStream): Pair<Long, Long> {
        val crc = CRC32()
        val buffer = ByteArray(STREAM_BUFFER_SIZE)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            crc.update(buffer, 0, read)
            total += read
        }
        return total to crc.value
    }

    /**
     * Streams a [File] directly into an aligned `STORED` ZIP entry without loading the file into RAM.
     */
    private fun writeStoredAlignedFile(
        zos: ZipOutputStream,
        counter: CountingOutputStream,
        name: String,
        file: File,
        alignment: Int
    ) {
        val crc = computeFileCrc32(file)
        writeStoredAlignedFromStream(
            zos = zos,
            counter = counter,
            name = name,
            size = file.length(),
            crc = crc,
            alignment = alignment
        ) {
            BufferedInputStream(FileInputStream(file), STREAM_BUFFER_SIZE)
        }
    }

    /**
     * Writes a small in-memory [ByteArray] as an aligned `STORED` ZIP entry.
     */
    private fun writeStoredAlignedBytes(
        zos: ZipOutputStream,
        counter: CountingOutputStream,
        name: String,
        data: ByteArray,
        alignment: Int
    ) {
        val crc = CRC32().apply { update(data) }.value
        writeStoredAlignedHeader(zos, counter, name, data.size.toLong(), crc, alignment)
        zos.write(data)
        zos.closeEntry()
    }

    /**
     * Streams an uncompressed (`STORED`) ZIP entry whose data payload starts on an exact
     * [alignment]-byte boundary (16384 for `.so` libs, 4 for `resources.arsc`), matching `zipalign`,
     * using a fixed 64 KB buffer so arbitrarily large APK entries never cause OOM.
     */
    private fun writeStoredAlignedFromStream(
        zos: ZipOutputStream,
        counter: CountingOutputStream,
        name: String,
        size: Long,
        crc: Long,
        alignment: Int,
        openStream: () -> InputStream
    ) {
        writeStoredAlignedHeader(zos, counter, name, size, crc, alignment)
        openStream().use { input ->
            input.copyTo(zos, bufferSize = STREAM_BUFFER_SIZE)
        }
        zos.closeEntry()
    }

    private fun writeStoredAlignedHeader(
        zos: ZipOutputStream,
        counter: CountingOutputStream,
        name: String,
        size: Long,
        crc: Long,
        alignment: Int
    ) {
        zos.flush()
        val nameBytesLen = name.toByteArray(Charsets.UTF_8).size
        // Local File Header is 30 fixed bytes + filename length + extra field length
        val headerBaseEnd = counter.bytesWritten + 30L + nameBytesLen
        val rem = (headerBaseEnd % alignment).toInt()
        val padLen = if (rem == 0) 0 else (alignment - rem)

        val entry = ZipEntry(name).apply {
            method = ZipEntry.STORED
            this.size = size
            this.compressedSize = size
            this.crc = crc
            if (padLen > 0) {
                extra = ByteArray(padLen)
            }
        }
        zos.putNextEntry(entry)
    }

    private class CountingOutputStream(out: OutputStream) : FilterOutputStream(out) {
        var bytesWritten: Long = 0L
            private set

        override fun write(b: Int) {
            out.write(b)
            bytesWritten++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            out.write(b, off, len)
            bytesWritten += len
        }
    }
}
