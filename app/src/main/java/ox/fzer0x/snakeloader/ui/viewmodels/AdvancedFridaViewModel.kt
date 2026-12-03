package ox.fzer0x.snakeloader.ui.viewmodels

import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import ox.fzer0x.snakeloader.SettingsManager
import ox.fzer0x.snakeloader.FridaManager
import ox.fzer0x.snakeloader.FridaBinaryDownloader
import ox.fzer0x.snakeloader.spoofer.DeviceSpooferManager

class AdvancedFridaViewModel(
    private val settingsManager: SettingsManager,
    private val spooferManager: DeviceSpooferManager? = null
) : ViewModel() {
    companion object {
        private const val TAG = "AdvancedFridaViewModel"
    }

    val selectedMode = mutableStateOf("combined")
    val selectedScripts = mutableStateOf<List<String>>(emptyList())
    val currentPackage = mutableStateOf("")
    val customScriptContents = mutableStateOf<Map<String, String>>(emptyMap())
    val isExecuting = mutableStateOf(false)
    val selectedFridaBinary = mutableStateOf("auto")
    val availableBinaries = mutableStateOf<Map<String, Boolean>>(emptyMap())
    val fridaStatus = mutableStateOf<Map<String, Any>>(emptyMap())
    val downloadProgress = mutableStateOf("")
    val isDownloading = mutableStateOf(false)
    val showRebootDialog = mutableStateOf(false)

    val useExceptorOff = mutableStateOf(settingsManager.useExceptorOff)
    val useRuntimeV8 = mutableStateOf(settingsManager.useRuntimeV8)
    val useNoPause = mutableStateOf(settingsManager.useNoPause)
    val useDebugLog = mutableStateOf(settingsManager.useDebugLog)

    fun toggleExceptorOff(enabled: Boolean) {
        useExceptorOff.value = enabled
        settingsManager.useExceptorOff = enabled
    }

    fun toggleRuntimeV8(enabled: Boolean) {
        useRuntimeV8.value = enabled
        settingsManager.useRuntimeV8 = enabled
    }

    fun toggleNoPause(enabled: Boolean) {
        useNoPause.value = enabled
        settingsManager.useNoPause = enabled
    }

    fun toggleDebugLog(enabled: Boolean) {
        useDebugLog.value = enabled
        settingsManager.useDebugLog = enabled
    }

    fun setSelectedMode(mode: String) {
        selectedMode.value = mode
    }

    fun setSelectedScripts(scripts: List<String>) {
        selectedScripts.value = scripts
    }

    fun setCurrentPackage(packageName: String) {
        currentPackage.value = packageName
        if (packageName.isNotEmpty()) {
            spooferManager?.onTargetAppSelected(packageName)
        }
    }

    fun addCustomScript(fileName: String, content: String) {
        customScriptContents.value = customScriptContents.value + (fileName to content)
    }

    fun setExecuting(executing: Boolean) {
        isExecuting.value = executing
    }

    fun setSelectedFridaBinary(binary: String) {
        selectedFridaBinary.value = binary
    }

    fun setAvailableBinaries(binaries: Map<String, Boolean>) {
        availableBinaries.value = binaries
    }

    fun setFridaStatus(status: Map<String, Any>) {
        fridaStatus.value = status
    }

    fun setAvailableBinaries(binaries: List<String>) {
        availableBinaries.value = binaries.associateWith { true }
    }

    fun clearCustomScripts() {
        customScriptContents.value = emptyMap()
    }

    val latestGitHubRelease = mutableStateOf("")

    fun checkLatestVersion(fridaManager: FridaManager) {
        viewModelScope.launch {
            val downloader = FridaBinaryDownloader(fridaManager.context, fridaManager.stealthConfig)
            val latest = downloader.getLatestVersion()
            if (latest != null) {
                latestGitHubRelease.value = latest
            }
        }
    }

    fun downloadBinary(fridaManager: FridaManager, type: String) {
        viewModelScope.launch {
            isDownloading.value = true
            downloadProgress.value = "Fetching latest release..."

            val downloader = FridaBinaryDownloader(fridaManager.context, fridaManager.stealthConfig)
            val latestVersion = latestGitHubRelease.value.ifEmpty {
                downloader.getLatestVersion()?.also { latestGitHubRelease.value = it }
            }

            if (latestVersion == null) {
                downloadProgress.value = "Failed to fetch version info"
                isDownloading.value = false
                return@launch
            }

            downloadProgress.value = "Downloading $type ($latestVersion)..."
            val success = downloader.downloadAndInstall(latestVersion, type) { progress: String ->
                downloadProgress.value = progress
            }

            if (success) {
                downloadProgress.value = "$type v$latestVersion installed!"
                setFridaStatus(fridaManager.getFridaStatus())
                setAvailableBinaries(fridaManager.getAvailableBinaries())
                showRebootDialog.value = true
            } else {
                downloadProgress.value = "Installation of $type failed"
            }

            isDownloading.value = false
        }
    }

    fun downloadAllBinaries(fridaManager: FridaManager) {
        viewModelScope.launch {
            isDownloading.value = true
            downloadProgress.value = "Fetching latest GitHub release..."

            val downloader = FridaBinaryDownloader(fridaManager.context, fridaManager.stealthConfig)
            val latestVersion = latestGitHubRelease.value.ifEmpty {
                downloader.getLatestVersion()?.also { latestGitHubRelease.value = it }
            }

            if (latestVersion == null) {
                downloadProgress.value = "Failed to fetch version info"
                isDownloading.value = false
                return@launch
            }

            val binaryTypes = listOf("server", "inject", "cli", "gadget")
            var allSuccess = true
            var anySuccess = false

            for (type in binaryTypes) {
                downloadProgress.value = "Downloading $type ($latestVersion)..."
                val success = downloader.downloadAndInstall(latestVersion, type) { progress: String ->
                    downloadProgress.value = progress
                }
                if (!success) {
                    allSuccess = false
                } else {
                    anySuccess = true
                }
            }

            if (anySuccess) {
                if (allSuccess) {
                    downloadProgress.value = "All Frida binaries (v$latestVersion) installed!"
                } else {
                    downloadProgress.value = "Some binaries installed, but others failed"
                }
                showRebootDialog.value = true
            } else {
                downloadProgress.value = "Some binaries failed to install"
            }

            setFridaStatus(fridaManager.getFridaStatus())
            setAvailableBinaries(fridaManager.getAvailableBinaries())
            isDownloading.value = false
        }
    }
}
