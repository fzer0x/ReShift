package ox.fzer0x.snakeloader.ui.viewmodels

import android.os.Bundle
import io.github.libxposed.service.HookedTarget
import io.github.libxposed.service.HotReloadResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import ox.fzer0x.snakeloader.ScriptManager
import ox.fzer0x.snakeloader.spoofer.DeviceProfile
import ox.fzer0x.snakeloader.spoofer.DeviceSpooferManager
import ox.fzer0x.snakeloader.spoofer.DeviceSpooferPresets
import ox.fzer0x.snakeloader.xposed.XposedServiceManager
import ox.fzer0x.snakeloader.xposed.XposedServiceState

data class SpooferUiState(
    val isEngineEnabled: Boolean = false,
    val profiles: List<DeviceProfile> = emptyList(),
    val packageMappings: Map<String, String> = emptyMap(),
    val globalProfileId: String? = null,
    val selectedProfile: DeviceProfile? = null
)

class DeviceSpooferViewModel(
    private val spooferManager: DeviceSpooferManager,
    private val scriptManager: ScriptManager
) : BaseViewModel() {

    private val _uiState = MutableStateFlow(SpooferUiState())
    val uiState: StateFlow<SpooferUiState> = _uiState.asStateFlow()

    val xposedState: StateFlow<XposedServiceState> = XposedServiceManager.state

    init {
        loadData()
        XposedServiceManager.refreshState()
    }

    fun loadData() {
        launchWithLoading {
            val config = spooferManager.loadConfig()
            val profiles = config.profiles.ifEmpty { DeviceSpooferPresets.ALL_PRESETS }
            val activeGlobal = config.globalProfileId?.let { id -> profiles.firstOrNull { it.profileId == id } }
            val selected = activeGlobal ?: profiles.firstOrNull()

            _uiState.value = SpooferUiState(
                isEngineEnabled = config.isEngineEnabled,
                profiles = profiles,
                packageMappings = config.packageMappings,
                globalProfileId = config.globalProfileId ?: selected?.profileId,
                selectedProfile = selected
            )
            XposedServiceManager.refreshState()
        }
    }

    fun refreshXposedState() {
        XposedServiceManager.refreshState()
    }

    fun toggleEngine(enabled: Boolean) {
        spooferManager.setEngineEnabled(enabled)
        _uiState.value = _uiState.value.copy(isEngineEnabled = enabled)
    }

    fun selectProfile(profile: DeviceProfile) {
        spooferManager.setGlobalProfile(profile.profileId)
        loadData()
    }

    fun saveProfile(profile: DeviceProfile) {
        spooferManager.addOrUpdateProfile(profile)
        loadData()
    }

    fun deleteProfile(profileId: String) {
        spooferManager.deleteProfile(profileId)
        loadData()
    }

    fun mapPackageToProfile(packageName: String, profileId: String?) {
        spooferManager.mapPackageToProfile(packageName, profileId)
        loadData()
    }

    fun addTargetApp(
        packageName: String,
        appLabel: String? = null,
        profileId: String? = null,
        alsoRequestScope: Boolean = true,
        onScopeResult: ((approved: Boolean, message: String) -> Unit)? = null
    ) {
        val targetProfileId = profileId ?: _uiState.value.globalProfileId ?: _uiState.value.selectedProfile?.profileId
        spooferManager.mapPackageToProfile(packageName, targetProfileId)
        if (appLabel != null) {
            spooferManager.onTargetAppSelected(packageName, appLabel)
        }
        loadData()

        if (alsoRequestScope) {
            XposedServiceManager.requestScope(listOf(packageName), onScopeResult)
        }
    }

    fun requestAppScope(
        packages: List<String>,
        onResult: ((approved: Boolean, message: String) -> Unit)? = null
    ) {
        XposedServiceManager.requestScope(packages, onResult)
    }

    fun removeAppScope(
        packages: List<String>,
        onResult: ((success: Boolean, message: String) -> Unit)? = null
    ) {
        XposedServiceManager.removeScope(packages, onResult)
    }

    fun hotReloadTarget(
        target: HookedTarget,
        onResult: ((HotReloadResult) -> Unit)? = null
    ) {
        val configJson = spooferManager.getConfigJson()
        XposedServiceManager.syncRemotePreferences(configJson)
        val extras = Bundle().apply {
            putString("config_json", configJson)
            putString("globalProfileId", _uiState.value.globalProfileId)
            putBoolean("isEngineEnabled", _uiState.value.isEngineEnabled)
        }
        XposedServiceManager.hotReloadTarget(target, extras, onResult)
    }

    fun hotReloadAll(
        onlyMappedPackages: Boolean = false,
        onComplete: ((succeeded: Int, total: Int, summary: String) -> Unit)? = null
    ) {
        val configJson = spooferManager.getConfigJson()
        XposedServiceManager.syncRemotePreferences(configJson)
        val filter = if (onlyMappedPackages) _uiState.value.packageMappings.keys else null
        val extras = Bundle().apply {
            putString("config_json", configJson)
            putString("globalProfileId", _uiState.value.globalProfileId)
            putBoolean("isEngineEnabled", _uiState.value.isEngineEnabled)
        }
        XposedServiceManager.hotReloadAll(filter, extras, onComplete)
    }

    fun clearXposedStatus() {
        XposedServiceManager.clearStatusMessage()
    }

    fun setGlobalProfile(profileId: String?) {
        spooferManager.setGlobalProfile(profileId)
        loadData()
    }

    fun applyPreset(preset: DeviceProfile) {
        spooferManager.addOrUpdateProfile(preset)
        spooferManager.setGlobalProfile(preset.profileId)
        loadData()
    }

    fun randomizeCurrentProfile() {
        val selected = _uiState.value.selectedProfile
        val randomized = DeviceSpooferPresets.generateRandomProfile(base = selected)
        spooferManager.addOrUpdateProfile(randomized)
        spooferManager.setGlobalProfile(randomized.profileId)
        loadData()
    }

    fun randomizeWidevineId() {
        val selected = _uiState.value.selectedProfile ?: return
        val updated = selected.copy(
            drmDeviceId = DeviceSpooferPresets.generateRandomWidevineId(),
            spoofWidevineId = true
        )
        spooferManager.addOrUpdateProfile(updated)
        spooferManager.setGlobalProfile(updated.profileId)
        loadData()
    }

    fun updateWidevineId(rawInput: String) {
        val selected = _uiState.value.selectedProfile ?: return
        val cleaned = rawInput.trim().removePrefix("0x").lowercase()
        if (cleaned.isEmpty()) return
        val updated = selected.copy(
            drmDeviceId = cleaned,
            spoofWidevineId = true
        )
        spooferManager.addOrUpdateProfile(updated)
        spooferManager.setGlobalProfile(updated.profileId)
        loadData()
    }

    fun setWidevineSpoofEnabled(enabled: Boolean) {
        val selected = _uiState.value.selectedProfile ?: return
        val updated = selected.copy(spoofWidevineId = enabled)
        spooferManager.addOrUpdateProfile(updated)
        spooferManager.setGlobalProfile(updated.profileId)
        loadData()
    }

    fun setWidevineSecurityLevel(level: String) {
        val selected = _uiState.value.selectedProfile ?: return
        val normalized = if (level.equals("L3", ignoreCase = true)) "L3" else "L1"
        val updated = selected.copy(widevineSecurityLevel = normalized)
        spooferManager.addOrUpdateProfile(updated)
        spooferManager.setGlobalProfile(updated.profileId)
        loadData()
    }
}
