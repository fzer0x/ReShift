package ox.fzer0x.snakeloader.ui.viewmodels

import android.content.Context
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ox.fzer0x.snakeloader.DownloadedScript
import ox.fzer0x.snakeloader.ScriptManager
import ox.fzer0x.snakeloader.patcher.ApkInspectionResult
import ox.fzer0x.snakeloader.patcher.ApkPatchConfig
import ox.fzer0x.snakeloader.patcher.ApkPatchOutcome
import ox.fzer0x.snakeloader.patcher.ApkSignerHelper
import ox.fzer0x.snakeloader.patcher.ApkSigningOptions
import ox.fzer0x.snakeloader.patcher.CustomKeystoreConfig
import ox.fzer0x.snakeloader.patcher.FridaApkPatcherEngine
import ox.fzer0x.snakeloader.patcher.GadgetInjectionMethod
import ox.fzer0x.snakeloader.patcher.GadgetInteractionMode
import ox.fzer0x.snakeloader.patcher.GadgetOnLoad
import ox.fzer0x.snakeloader.patcher.GadgetPortConflict
import ox.fzer0x.snakeloader.patcher.GadgetRuntime
import ox.fzer0x.snakeloader.patcher.GadgetSourcePreset
import ox.fzer0x.snakeloader.patcher.ManifestPatchOptions
import ox.fzer0x.snakeloader.patcher.SplitApkInstaller
import ox.fzer0x.snakeloader.patcher.XapkManifestInfo
import java.io.File
import java.io.FileOutputStream

data class InstalledApkItem(
    val packageName: String,
    val label: String,
    val apkPath: String,
    val splitApkPaths: List<String> = emptyList()
) {
    val isSplitApp: Boolean get() = splitApkPaths.isNotEmpty()
}

class FridaPatcherViewModel(
    private val scriptManager: ScriptManager
) : ViewModel() {

    private val _inspection = MutableStateFlow<ApkInspectionResult?>(null)
    val inspection: StateFlow<ApkInspectionResult?> = _inspection.asStateFlow()

    private val _selectedAbis = MutableStateFlow<Set<String>>(emptySet())
    val selectedAbis: StateFlow<Set<String>> = _selectedAbis.asStateFlow()

    private val _selectedTargetSo = MutableStateFlow("")
    val selectedTargetSo: StateFlow<String> = _selectedTargetSo.asStateFlow()

    private val _gadgetLibName = MutableStateFlow("libfrida-gadget.so")
    val gadgetLibName: StateFlow<String> = _gadgetLibName.asStateFlow()

    private val _embeddedScriptName = MutableStateFlow("libfrida-script.so")
    val embeddedScriptName: StateFlow<String> = _embeddedScriptName.asStateFlow()

    private val _gadgetSourcePreset = MutableStateFlow(GadgetSourcePreset.OFFICIAL)
    val gadgetSourcePreset: StateFlow<GadgetSourcePreset> = _gadgetSourcePreset.asStateFlow()

    private val _customGadgetRepoOrUrl = MutableStateFlow("")
    val customGadgetRepoOrUrl: StateFlow<String> = _customGadgetRepoOrUrl.asStateFlow()

    private val _requestedGadgetVersion = MutableStateFlow("")
    val requestedGadgetVersion: StateFlow<String> = _requestedGadgetVersion.asStateFlow()

    private val _mode = MutableStateFlow(GadgetInteractionMode.LISTEN)
    val mode: StateFlow<GadgetInteractionMode> = _mode.asStateFlow()

    private val _listenAddress = MutableStateFlow("127.0.0.1")
    val listenAddress: StateFlow<String> = _listenAddress.asStateFlow()

    private val _listenPort = MutableStateFlow("27042")
    val listenPort: StateFlow<String> = _listenPort.asStateFlow()

    private val _onLoad = MutableStateFlow(GadgetOnLoad.WAIT)
    val onLoad: StateFlow<GadgetOnLoad> = _onLoad.asStateFlow()

    private val _runtime = MutableStateFlow(GadgetRuntime.DEFAULT)
    val runtime: StateFlow<GadgetRuntime> = _runtime.asStateFlow()

    private val _onPortConflict = MutableStateFlow(GadgetPortConflict.FAIL)
    val onPortConflict: StateFlow<GadgetPortConflict> = _onPortConflict.asStateFlow()

    private val _scriptDirectoryPath = MutableStateFlow("/data/local/tmp/frida_scripts")
    val scriptDirectoryPath: StateFlow<String> = _scriptDirectoryPath.asStateFlow()

    private val _manifestOptions = MutableStateFlow(ManifestPatchOptions())
    val manifestOptions: StateFlow<ManifestPatchOptions> = _manifestOptions.asStateFlow()

    private val _patchGadgetSoname = MutableStateFlow(true)
    val patchGadgetSoname: StateFlow<Boolean> = _patchGadgetSoname.asStateFlow()

    private val _injectionMethod = MutableStateFlow(GadgetInjectionMethod.ELF_DT_NEEDED)
    val injectionMethod: StateFlow<GadgetInjectionMethod> = _injectionMethod.asStateFlow()

    private val _prependDtNeeded = MutableStateFlow(true)
    val prependDtNeeded: StateFlow<Boolean> = _prependDtNeeded.asStateFlow()

    private val _customKeystoreFile = MutableStateFlow<File?>(null)
    val customKeystoreFile: StateFlow<File?> = _customKeystoreFile.asStateFlow()

    private val _customKeystoreStorePass = MutableStateFlow("")
    val customKeystoreStorePass: StateFlow<String> = _customKeystoreStorePass.asStateFlow()

    private val _customKeystoreAlias = MutableStateFlow("")
    val customKeystoreAlias: StateFlow<String> = _customKeystoreAlias.asStateFlow()

    private val _customKeystoreKeyPass = MutableStateFlow("")
    val customKeystoreKeyPass: StateFlow<String> = _customKeystoreKeyPass.asStateFlow()

    private val _customKeystoreStatus = MutableStateFlow<String?>(null)
    val customKeystoreStatus: StateFlow<String?> = _customKeystoreStatus.asStateFlow()

    private val _signingOptions = MutableStateFlow(ApkSigningOptions())
    val signingOptions: StateFlow<ApkSigningOptions> = _signingOptions.asStateFlow()

    private val _availableScripts = MutableStateFlow<List<DownloadedScript>>(emptyList())
    val availableScripts: StateFlow<List<DownloadedScript>> = _availableScripts.asStateFlow()

    private val _selectedScriptIds = MutableStateFlow<List<String>>(emptyList())
    val selectedScriptIds: StateFlow<List<String>> = _selectedScriptIds.asStateFlow()

    private val _customGadgetFile = MutableStateFlow<File?>(null)
    val customGadgetFile: StateFlow<File?> = _customGadgetFile.asStateFlow()

    private val _installedApps = MutableStateFlow<List<InstalledApkItem>>(emptyList())
    val installedApps: StateFlow<List<InstalledApkItem>> = _installedApps.asStateFlow()

    private val _isInspecting = MutableStateFlow(false)
    val isInspecting: StateFlow<Boolean> = _isInspecting.asStateFlow()

    private val _isPatching = MutableStateFlow(false)
    val isPatching: StateFlow<Boolean> = _isPatching.asStateFlow()

    private val _isInstalling = MutableStateFlow(false)
    val isInstalling: StateFlow<Boolean> = _isInstalling.asStateFlow()

    private val _progress = MutableStateFlow(0f)
    val progress: StateFlow<Float> = _progress.asStateFlow()

    private val _statusText = MutableStateFlow("Select an .apk / .apks / .xapk file or installed app to begin.")
    val statusText: StateFlow<String> = _statusText.asStateFlow()

    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs.asStateFlow()

    private val _lastOutcome = MutableStateFlow<ApkPatchOutcome?>(null)
    val lastOutcome: StateFlow<ApkPatchOutcome?> = _lastOutcome.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    private val _detectedObbFiles = MutableStateFlow<List<String>>(emptyList())
    val detectedObbFiles: StateFlow<List<String>> = _detectedObbFiles.asStateFlow()

    private val _hasObbBackup = MutableStateFlow(false)
    val hasObbBackup: StateFlow<Boolean> = _hasObbBackup.asStateFlow()

    private val _extractedXapkObbFiles = MutableStateFlow<List<File>>(emptyList())
    val extractedXapkObbFiles: StateFlow<List<File>> = _extractedXapkObbFiles.asStateFlow()

    private val _isXapkSource = MutableStateFlow(false)
    val isXapkSource: StateFlow<Boolean> = _isXapkSource.asStateFlow()

    private val _xapkManifest = MutableStateFlow<XapkManifestInfo?>(null)
    val xapkManifest: StateFlow<XapkManifestInfo?> = _xapkManifest.asStateFlow()

    private val _obbStatusMessage = MutableStateFlow<String?>(null)
    val obbStatusMessage: StateFlow<String?> = _obbStatusMessage.asStateFlow()

    init {
        refreshScripts()
        viewModelScope.launch {
            SplitApkInstaller.events.collect { event ->
                _isInstalling.value = false
                _statusText.value = event.message
                appendLog(if (event.isSuccess) "INSTALL OK: ${event.message}" else "INSTALL: ${event.message}")
                if (event.isSuccess) {
                    autoRestoreObbsAfterInstall()
                } else if (event.status != android.content.pm.PackageInstaller.STATUS_FAILURE_ABORTED) {
                    _errorMessage.value = event.message
                }
            }
        }
    }

    fun refreshScripts() {
        val list = scriptManager.getScripts()
        _availableScripts.value = list
        val validIds = list.map { it.id }.toSet()
        val kept = _selectedScriptIds.value.filter { it in validIds }
        _selectedScriptIds.value = if (kept.isNotEmpty()) kept else list.take(1).map { it.id }
    }

    fun loadInstalledApps(context: Context) {
        viewModelScope.launch(Dispatchers.IO) {
            val pm = context.packageManager
            val apps = pm.getInstalledApplications(0)
                .filter { (it.flags and ApplicationInfo.FLAG_SYSTEM) == 0 && !it.sourceDir.isNullOrBlank() }
                .map { info ->
                    val label = runCatching { pm.getApplicationLabel(info).toString() }.getOrDefault(info.packageName)
                    val splits = info.splitSourceDirs.orEmpty().filter { File(it).exists() }
                    InstalledApkItem(
                        packageName = info.packageName,
                        label = label,
                        apkPath = info.sourceDir,
                        splitApkPaths = splits
                    )
                }
                .sortedBy { it.label.lowercase() }
            _installedApps.value = apps
        }
    }

    fun selectInstalledApp(context: Context, item: InstalledApkItem) {
        viewModelScope.launch(Dispatchers.IO) {
            _isInspecting.value = true
            _errorMessage.value = null
            _lastOutcome.value = null
            val totalApks = 1 + item.splitApkPaths.size
            appendLog("Inspecting installed app: ${item.label} (${item.packageName}, $totalApks APK(s))...")
            try {
                val srcBase = File(item.apkPath)
                if (!srcBase.exists() || !srcBase.canRead()) {
                    throw IllegalStateException("Cannot read base APK at ${item.apkPath}")
                }
                val workDir = File(context.cacheDir, "patcher_work/current").apply {
                    if (exists()) deleteRecursively()
                    mkdirs()
                }
                val workBase = File(workDir, "base.apk")
                srcBase.copyTo(workBase, overwrite = true)

                val copiedSplits = mutableListOf<File>()
                item.splitApkPaths.forEachIndexed { idx, splitPath ->
                    val srcSplit = File(splitPath)
                    if (srcSplit.exists() && srcSplit.canRead()) {
                        val splitName = srcSplit.name.ifBlank { "split_$idx.apk" }
                        val dstSplit = File(workDir, splitName)
                        srcSplit.copyTo(dstSplit, overwrite = true)
                        copiedSplits.add(dstSplit)
                    }
                }
                _isXapkSource.value = false
                _xapkManifest.value = null
                _extractedXapkObbFiles.value = emptyList()
                inspectLoadedApkSet(context, workBase, copiedSplits)
            } catch (e: Exception) {
                _errorMessage.value = "Failed to load APK: ${e.message}"
                appendLog("ERROR: ${e.message}")
            } finally {
                _isInspecting.value = false
            }
        }
    }

    fun importApkFromUri(context: Context, uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            _isInspecting.value = true
            _errorMessage.value = null
            _lastOutcome.value = null
            try {
                val displayName = resolveDisplayName(context, uri) ?: "selected.apk"
                appendLog("Importing '$displayName'...")
                val workDir = File(context.cacheDir, "patcher_work/current").apply {
                    if (exists()) deleteRecursively()
                    mkdirs()
                }
                val safeName = displayName.replace(Regex("[^A-Za-z0-9._-]"), "_")
                val outFile = File(workDir, safeName)

                context.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(outFile).use { output ->
                        input.copyTo(output, bufferSize = 64 * 1024)
                    }
                } ?: throw IllegalStateException("Unable to open selected file stream")

                val extracted = FridaApkPatcherEngine.extractBundleApks(
                    archiveFile = outFile,
                    extractDir = File(workDir, "extracted_bundle")
                )
                if (extracted.isBundleArchive) {
                    // Free the temporary copy of multi-GB .xapk/.apks archives immediately after extraction
                    runCatching { if (outFile.exists() && outFile != extracted.baseApk) outFile.delete() }
                    val kind = if (extracted.isXapk) "XAPK" else "Split-APK"
                    appendLog("Extracted $kind bundle: base=${extracted.baseApk.name} + ${extracted.splitApks.size} split(s)")
                }
                _isXapkSource.value = extracted.isXapk
                _xapkManifest.value = extracted.xapkManifest
                _extractedXapkObbFiles.value = extracted.obbFiles
                if (extracted.obbFiles.isNotEmpty()) {
                    appendLog("Extracted ${extracted.obbFiles.size} OBB file(s) from .xapk: ${extracted.obbFiles.joinToString { it.name }}")
                }
                inspectLoadedApkSet(context, extracted.baseApk, extracted.splitApks)
            } catch (e: Exception) {
                _errorMessage.value = "APK import failed: ${e.message}"
                appendLog("ERROR: ${e.message}")
            } finally {
                _isInspecting.value = false
            }
        }
    }

    fun importCustomGadgetFromUri(context: Context, uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val displayName = resolveDisplayName(context, uri) ?: "custom-frida-gadget.so"
                val workDir = File(context.filesDir, "frida_gadgets/custom").apply { mkdirs() }
                val outFile = File(workDir, displayName.replace(Regex("[^A-Za-z0-9._-]"), "_"))
                context.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(outFile).use { output ->
                        input.copyTo(output, bufferSize = 64 * 1024)
                    }
                } ?: throw IllegalStateException("Unable to open gadget file")
                _customGadgetFile.value = outFile
                appendLog("Loaded custom Frida Gadget: ${outFile.name} (${outFile.length() / (1024 * 1024)} MB)")
            } catch (e: Exception) {
                _errorMessage.value = "Failed to import custom gadget: ${e.message}"
            }
        }
    }

    fun clearCustomGadget() {
        _customGadgetFile.value = null
    }

    private fun inspectLoadedApkSet(context: Context, baseApk: File, splitApks: List<File>) {
        val result = FridaApkPatcherEngine.inspectApkSet(baseApk, splitApks, context)
        _inspection.value = result
        val splitInfo = if (result.isSplitBundle) " [${result.allApkFiles.size} APKs]" else ""
        if (result.abis.isEmpty()) {
            // Pure Java/Kotlin APK -> auto-select DEX ContentProvider injection fallback with arm64-v8a
            _injectionMethod.value = GadgetInjectionMethod.DEX_CONTENT_PROVIDER
            _selectedAbis.value = setOf("arm64-v8a")
            _selectedTargetSo.value = ""
            _statusText.value = "Pure DEX APK$splitInfo: Auto-selected DEX ContentProvider loader (arm64-v8a)."
        } else {
            _injectionMethod.value = GadgetInjectionMethod.ELF_DT_NEEDED
            val defaultAbis = if ("arm64-v8a" in result.abis) setOf("arm64-v8a") else result.abis.take(1).toSet()
            _selectedAbis.value = defaultAbis
            _selectedTargetSo.value = result.recommendedTargetLib.orEmpty()
            _statusText.value = "Ready$splitInfo: ${result.abis.size} ABI(s), target=${result.recommendedTargetLib ?: "none"}"
        }
        appendLog(
            "Inspected ${baseApk.name}$splitInfo (${result.fileSizeBytes / (1024 * 1024)} MB) | " +
                "ABIs=${result.abis.joinToString().ifBlank { "none (DEX fallback)" }} | " +
                "recommended=${result.recommendedTargetLib ?: "GadgetInitProvider"}"
        )
        refreshObbState(result.packageName)
    }

    fun refreshObbState(packageName: String? = _inspection.value?.packageName) {
        val pkg = packageName?.takeIf { it.isNotBlank() }
        if (pkg == null) {
            _detectedObbFiles.value = emptyList()
            _hasObbBackup.value = false
            _obbStatusMessage.value = null
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val obbs = FridaApkPatcherEngine.detectInstalledObbFiles(pkg)
            val hasBak = FridaApkPatcherEngine.hasObbBackup(pkg)
            _detectedObbFiles.value = obbs
            _hasObbBackup.value = hasBak
            if (obbs.isNotEmpty()) {
                appendLog("WARNING: Detected ${obbs.size} OBB file(s) for $pkg (${obbs.joinToString()}) — back up before uninstalling original!")
            } else if (hasBak) {
                appendLog("Found ReShift OBB backup for $pkg (ready to restore after install).")
            }
        }
    }

    fun backupObbForCurrentApp() {
        val pkg = _inspection.value?.packageName?.takeIf { it.isNotBlank() } ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val res = FridaApkPatcherEngine.backupInstalledObb(pkg)
            res.onSuccess { msg ->
                _obbStatusMessage.value = msg
                _hasObbBackup.value = true
                _detectedObbFiles.value = emptyList()
                appendLog("OBB BACKUP: $msg")
            }.onFailure { e ->
                _obbStatusMessage.value = "Backup failed: ${e.message}"
                appendLog("OBB BACKUP ERROR: ${e.message}")
            }
        }
    }

    fun restoreObbForCurrentApp() {
        val pkg = _inspection.value?.packageName?.takeIf { it.isNotBlank() } ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val xapkObbs = _extractedXapkObbFiles.value
            val res = if (_hasObbBackup.value) {
                FridaApkPatcherEngine.restoreObbBackup(pkg)
            } else if (xapkObbs.isNotEmpty()) {
                FridaApkPatcherEngine.deployExtractedObbs(pkg, xapkObbs)
            } else {
                Result.failure(IllegalStateException("No OBB backup or XAPK OBB found for $pkg."))
            }
            res.onSuccess { msg ->
                _obbStatusMessage.value = msg
                _hasObbBackup.value = FridaApkPatcherEngine.hasObbBackup(pkg)
                _detectedObbFiles.value = FridaApkPatcherEngine.detectInstalledObbFiles(pkg)
                appendLog("OBB RESTORE: $msg")
            }.onFailure { e ->
                _obbStatusMessage.value = "Restore failed: ${e.message}"
                appendLog("OBB RESTORE ERROR: ${e.message}")
            }
        }
    }

    private fun autoRestoreObbsAfterInstall() {
        val pkg = _inspection.value?.packageName?.takeIf { it.isNotBlank() } ?: return
        val hasBak = _hasObbBackup.value
        val xapkObbs = _extractedXapkObbFiles.value
        if (!hasBak && xapkObbs.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            appendLog("Auto-restoring OBB data for $pkg after install...")
            val res = if (hasBak) {
                FridaApkPatcherEngine.restoreObbBackup(pkg)
            } else {
                FridaApkPatcherEngine.deployExtractedObbs(pkg, xapkObbs)
            }
            res.onSuccess { msg ->
                _obbStatusMessage.value = msg
                _hasObbBackup.value = FridaApkPatcherEngine.hasObbBackup(pkg)
                _detectedObbFiles.value = FridaApkPatcherEngine.detectInstalledObbFiles(pkg)
                appendLog("AUTO OBB RESTORE OK: $msg")
            }.onFailure { e ->
                _obbStatusMessage.value = "Auto OBB restore failed: ${e.message}"
                appendLog("AUTO OBB RESTORE ERROR: ${e.message}")
            }
        }
    }

    fun toggleAbi(abi: String) {
        val current = _selectedAbis.value.toMutableSet()
        if (abi in current) {
            if (current.size > 1) current.remove(abi)
        } else {
            current.add(abi)
        }
        _selectedAbis.value = current
    }

    fun setTargetSo(soName: String) {
        _selectedTargetSo.value = soName
    }

    fun setGadgetLibName(name: String) {
        _gadgetLibName.value = name
    }

    fun setMode(mode: GadgetInteractionMode) {
        _mode.value = mode
    }

    fun setListenAddress(addr: String) {
        _listenAddress.value = addr
    }

    fun setListenPort(port: String) {
        _listenPort.value = port.filter { it.isDigit() }.take(5)
    }

    fun setOnLoad(onLoad: GadgetOnLoad) {
        _onLoad.value = onLoad
    }

    fun setRuntime(runtime: GadgetRuntime) {
        _runtime.value = runtime
    }

    fun setPortConflict(conflict: GadgetPortConflict) {
        _onPortConflict.value = conflict
    }

    fun setScriptDirectoryPath(path: String) {
        _scriptDirectoryPath.value = path
    }

    fun toggleScriptSelection(scriptId: String) {
        val cur = _selectedScriptIds.value.toMutableList()
        if (scriptId in cur) {
            cur.remove(scriptId)
        } else {
            cur.add(scriptId)
        }
        _selectedScriptIds.value = cur
    }

    fun setEmbeddedScriptName(name: String) {
        _embeddedScriptName.value = name
    }

    fun setGadgetSourcePreset(preset: GadgetSourcePreset) {
        _gadgetSourcePreset.value = preset
    }

    fun setCustomGadgetRepoOrUrl(value: String) {
        _customGadgetRepoOrUrl.value = value
    }

    fun setRequestedGadgetVersion(version: String) {
        _requestedGadgetVersion.value = version
    }

    fun generateStealthGadgetName() {
        val existing = _inspection.value?.nativeLibsByAbi?.values?.flatten().orEmpty()
        val pair = FridaApkPatcherEngine.generateStealthLibPair(existing)
        _gadgetLibName.value = pair.gadgetLibName
        _embeddedScriptName.value = pair.scriptLibName
    }

    fun togglePatchGadgetSoname() {
        _patchGadgetSoname.value = !_patchGadgetSoname.value
    }

    fun setInjectionMethod(method: GadgetInjectionMethod) {
        _injectionMethod.value = method
        if (method == GadgetInjectionMethod.DEX_CONTENT_PROVIDER && _selectedAbis.value.isEmpty()) {
            _selectedAbis.value = setOf("arm64-v8a")
        }
    }

    fun togglePrependDtNeeded() {
        _prependDtNeeded.value = !_prependDtNeeded.value
    }

    fun importCustomKeystoreFromUri(context: Context, uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val displayName = resolveDisplayName(context, uri) ?: "custom.p12"
                val dir = File(context.filesDir, "keystore/custom").apply { mkdirs() }
                val outFile = File(dir, displayName.replace(Regex("[^A-Za-z0-9._-]"), "_"))
                context.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(outFile).use { output ->
                        input.copyTo(output, bufferSize = 64 * 1024)
                    }
                } ?: throw IllegalStateException("Unable to open keystore stream")
                _customKeystoreFile.value = outFile
                _customKeystoreStatus.value = "Loaded ${outFile.name} — enter password & tap Verify."
                appendLog("Imported custom keystore: ${outFile.name}")
            } catch (e: Exception) {
                _errorMessage.value = "Keystore import failed: ${e.message}"
            }
        }
    }

    fun setCustomKeystoreStorePass(pass: String) {
        _customKeystoreStorePass.value = pass
    }

    fun setCustomKeystoreAlias(alias: String) {
        _customKeystoreAlias.value = alias
    }

    fun setCustomKeystoreKeyPass(pass: String) {
        _customKeystoreKeyPass.value = pass
    }

    fun validateCustomKeystore() {
        val file = _customKeystoreFile.value ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val cfg = CustomKeystoreConfig(
                keystoreFile = file,
                storePassword = _customKeystoreStorePass.value,
                keyAlias = _customKeystoreAlias.value,
                keyPassword = _customKeystoreKeyPass.value
            )
            val res = ApkSignerHelper.validateCustomKeystore(cfg)
            _customKeystoreStatus.value = res.fold(
                onSuccess = { "OK: $it" },
                onFailure = { "Error: ${it.message}" }
            )
        }
    }

    fun clearCustomKeystore() {
        _customKeystoreFile.value = null
        _customKeystoreStorePass.value = ""
        _customKeystoreAlias.value = ""
        _customKeystoreKeyPass.value = ""
        _customKeystoreStatus.value = null
    }

    fun toggleEnsureInternet() {
        val cur = _manifestOptions.value
        _manifestOptions.value = cur.copy(ensureInternetPermission = !cur.ensureInternetPermission)
    }

    fun toggleForceDebuggable() {
        val cur = _manifestOptions.value
        _manifestOptions.value = cur.copy(forceDebuggable = !cur.forceDebuggable)
    }

    fun toggleForceExtractNativeLibs() {
        val cur = _manifestOptions.value
        _manifestOptions.value = cur.copy(forceExtractNativeLibs = !cur.forceExtractNativeLibs)
    }

    fun toggleV1Signing() {
        val cur = _signingOptions.value
        val nextV1 = !cur.v1Enabled
        if (nextV1 || cur.v2Enabled || cur.v3Enabled) {
            _signingOptions.value = cur.copy(v1Enabled = nextV1)
        }
    }

    fun toggleV2Signing() {
        val cur = _signingOptions.value
        val nextV2 = !cur.v2Enabled
        if (cur.v1Enabled || nextV2 || cur.v3Enabled) {
            _signingOptions.value = cur.copy(v2Enabled = nextV2)
        }
    }

    fun toggleV3Signing() {
        val cur = _signingOptions.value
        val nextV3 = !cur.v3Enabled
        if (cur.v1Enabled || cur.v2Enabled || nextV3) {
            _signingOptions.value = cur.copy(v3Enabled = nextV3)
        }
    }

    fun startPatch(context: Context) {
        val insp = _inspection.value
        if (insp == null) {
            _errorMessage.value = "Please select an APK first."
            return
        }
        val abis = _selectedAbis.value
        val targetSo = _selectedTargetSo.value.trim()
        val method = _injectionMethod.value
        if (abis.isEmpty()) {
            _errorMessage.value = "Select at least one target ABI."
            return
        }
        if (method == GadgetInjectionMethod.ELF_DT_NEEDED && targetSo.isBlank()) {
            _errorMessage.value = "Select a target .so library (or switch to DEX ContentProvider mode)."
            return
        }
        if (_isPatching.value) return

        viewModelScope.launch(Dispatchers.IO) {
            _isPatching.value = true
            _errorMessage.value = null
            _lastOutcome.value = null
            _progress.value = 0.02f
            _statusText.value = "Preparing Frida Gadget binaries..."

            try {
                // 1. Resolve or download Frida Gadget per selected ABI
                val gadgetsByAbi = LinkedHashMap<String, File>()
                val customFile = _customGadgetFile.value
                for (abi in abis) {
                    val gadget = FridaApkPatcherEngine.resolveOrDownloadGadgetForAbi(
                        context = context,
                        abi = abi,
                        requestedVersion = _requestedGadgetVersion.value.takeIf { it.isNotBlank() },
                        customFile = customFile,
                        sourcePreset = _gadgetSourcePreset.value,
                        customRepoOrUrl = _customGadgetRepoOrUrl.value.takeIf { it.isNotBlank() },
                        onLog = { msg -> appendLog(msg) }
                    ) ?: throw IllegalStateException("Could not acquire ${_gadgetSourcePreset.value.label} binary for ABI '$abi'.")
                    gadgetsByAbi[abi] = gadget
                }

                // 2. Build patch config & output location inside FileProvider-accessible directory
                val outDir = File(context.filesDir, "patched_apks").apply { mkdirs() }
                val baseName = (insp.packageName ?: insp.apkFile.nameWithoutExtension)
                    .replace(Regex("[^A-Za-z0-9._-]"), "_")
                val outApk = File(outDir, "${baseName}_frida_patched.apk")
                val keystoreFile = File(context.filesDir, "keystore/reshift_patcher.p12")

                val embeddedJs = if (_mode.value == GadgetInteractionMode.SCRIPT) {
                    val byId = _availableScripts.value.associateBy { it.id }
                    val orderedScripts = _selectedScriptIds.value.mapNotNull { id ->
                        byId[id]?.let { it.name to it.content }
                    }
                    FridaApkPatcherEngine.bundleScripts(orderedScripts)
                } else null

                val effectiveMinSdk = insp.manifestInfo?.minSdkVersion?.coerceIn(21, 35)
                    ?: _signingOptions.value.minSdkVersion

                val customKsConfig = _customKeystoreFile.value?.let { ksFile ->
                    CustomKeystoreConfig(
                        keystoreFile = ksFile,
                        storePassword = _customKeystoreStorePass.value,
                        keyAlias = _customKeystoreAlias.value,
                        keyPassword = _customKeystoreKeyPass.value
                    )
                }

                val config = ApkPatchConfig(
                    inputApk = insp.apkFile,
                    outputApk = outApk,
                    targetAbis = abis,
                    targetSoName = targetSo,
                    gadgetLibName = _gadgetLibName.value,
                    mode = _mode.value,
                    listenAddress = _listenAddress.value,
                    listenPort = _listenPort.value.toIntOrNull() ?: 27042,
                    onLoad = _onLoad.value,
                    runtime = _runtime.value,
                    onPortConflict = _onPortConflict.value,
                    scriptDirectoryPath = _scriptDirectoryPath.value,
                    embeddedScriptContent = embeddedJs,
                    embeddedScriptName = _embeddedScriptName.value,
                    manifestOptions = _manifestOptions.value,
                    patchGadgetSoname = _patchGadgetSoname.value,
                    injectionMethod = method,
                    prependDtNeeded = _prependDtNeeded.value,
                    packageNameForProvider = insp.packageName,
                    signingOptions = _signingOptions.value.copy(
                        minSdkVersion = effectiveMinSdk,
                        customKeystore = customKsConfig
                    )
                )

                val xapkObbs = _extractedXapkObbFiles.value
                val outputAsXapk = _isXapkSource.value || xapkObbs.isNotEmpty()
                val outcome = if (insp.isSplitBundle || outputAsXapk) {
                    val splitOutDir = File(outDir, "${baseName}_frida_splits")
                    val ext = if (outputAsXapk) "xapk" else "apks"
                    val bundleArchive = File(outDir, "${baseName}_frida_patched.$ext")
                    FridaApkPatcherEngine.patchApkBundle(
                        baseApk = insp.apkFile,
                        splitApks = insp.splitApkFiles,
                        outputDir = splitOutDir,
                        bundleOutputArchive = bundleArchive,
                        config = config,
                        gadgetFilesByAbi = gadgetsByAbi,
                        keystoreFile = keystoreFile,
                        obbFiles = xapkObbs,
                        packageName = insp.packageName ?: _xapkManifest.value?.packageName,
                        appLabel = insp.appLabel ?: _xapkManifest.value?.appName,
                        xapkManifest = _xapkManifest.value,
                        outputAsXapk = outputAsXapk,
                        onProgress = { pct, msg ->
                            _progress.value = pct
                            _statusText.value = msg
                            appendLog(msg)
                        }
                    )
                } else {
                    FridaApkPatcherEngine.patchApk(
                        config = config,
                        gadgetFilesByAbi = gadgetsByAbi,
                        keystoreFile = keystoreFile,
                        onProgress = { pct, msg ->
                            _progress.value = pct
                            _statusText.value = msg
                            appendLog(msg)
                        }
                    )
                }

                withContext(Dispatchers.Main) {
                    _lastOutcome.value = outcome
                    val desc = when {
                        outcome.isXapkBundle ->
                            "Success! Patched .XAPK (${outcome.installApkFiles.size} APK(s) + ${outcome.packagedObbCount} OBB(s), ${outcome.outputSizeBytes / (1024 * 1024)} MB) ready."
                        outcome.isSplitBundle ->
                            "Success! Split-APK bundle (${outcome.installApkFiles.size} APKs, ${outcome.outputSizeBytes / (1024 * 1024)} MB) ready."
                        else ->
                            "Success! Signed APK saved (${outcome.outputSizeBytes / (1024 * 1024)} MB)."
                    }
                    _statusText.value = desc
                }
            } catch (e: Exception) {
                _errorMessage.value = e.message ?: "Patching failed"
                _statusText.value = "Patching failed."
                appendLog("ERROR: ${e.message ?: e::class.java.simpleName}")
            } finally {
                _isPatching.value = false
            }
        }
    }

    fun installOutcome(context: Context, outcome: ApkPatchOutcome) {
        if (_isInstalling.value) return
        viewModelScope.launch {
            _isInstalling.value = true
            _errorMessage.value = null
            appendLog("Starting PackageInstaller session for ${outcome.installApkFiles.size} APK(s)...")
            val result = SplitApkInstaller.installApkSet(
                context = context,
                apkFiles = outcome.installApkFiles,
                onProgress = { msg ->
                    _statusText.value = msg
                    appendLog(msg)
                }
            )
            result.onFailure { e ->
                _isInstalling.value = false
                val msg = e.message ?: "Installation failed"
                _errorMessage.value = msg
                appendLog("INSTALL ERROR: $msg")
            }
        }
    }

    private fun appendLog(line: String) {
        val current = _logs.value
        _logs.value = (current + line).takeLast(60)
    }

    private fun resolveDisplayName(context: Context, uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
    }
}
