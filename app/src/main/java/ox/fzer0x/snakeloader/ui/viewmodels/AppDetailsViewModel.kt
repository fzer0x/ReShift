package ox.fzer0x.snakeloader.ui.viewmodels

import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.ViewModel
import ox.fzer0x.snakeloader.AppLaunchConfig
import ox.fzer0x.snakeloader.DownloadedScript
import ox.fzer0x.snakeloader.ScriptManager
import ox.fzer0x.snakeloader.SettingsManager

class AppDetailsViewModel(
    private val packageName: String,
    private val scriptManager: ScriptManager,
    private val settingsManager: SettingsManager
) : ViewModel() {

    private val _assignedScripts = mutableStateOf(scriptManager.getAssignmentsForApp(packageName))
    val assignedScripts: State<List<DownloadedScript>> = _assignedScripts

    private val _allScripts = mutableStateOf(scriptManager.getScripts())
    val allScripts: State<List<DownloadedScript>> = _allScripts

    private val appConfig = settingsManager.getAppLaunchConfig(packageName)
    private val initialAssigned = scriptManager.getAssignmentsForApp(packageName)

    val useExceptorOff = mutableStateOf(
        appConfig.useExceptorOff ?: if (initialAssigned.any { it.metadata.useExceptorOff == true }) true else settingsManager.useExceptorOff
    )
    val useRuntimeV8 = mutableStateOf(
        appConfig.useRuntimeV8 ?: if (initialAssigned.any { it.metadata.runtime?.equals("v8", ignoreCase = true) == true }) true else settingsManager.useRuntimeV8
    )
    val useNoPause = mutableStateOf(
        appConfig.useNoPause ?: if (initialAssigned.any { it.metadata.useNoPause == true }) true else settingsManager.useNoPause
    )
    val useDebugLog = mutableStateOf(
        appConfig.useDebugLog ?: settingsManager.useDebugLog
    )

    fun refreshScripts() {
        val currentAssigned = scriptManager.getAssignmentsForApp(packageName)
        _assignedScripts.value = currentAssigned
        _allScripts.value = scriptManager.getScripts()

        val currentAppConfig = settingsManager.getAppLaunchConfig(packageName)
        val hasV8 = currentAssigned.any { it.metadata.runtime?.equals("v8", ignoreCase = true) == true }
        val hasNoPause = currentAssigned.any { it.metadata.useNoPause == true }
        val hasExceptorOff = currentAssigned.any { it.metadata.useExceptorOff == true }

        useRuntimeV8.value = currentAppConfig.useRuntimeV8 ?: (if (hasV8) true else null) ?: settingsManager.useRuntimeV8
        useNoPause.value = currentAppConfig.useNoPause ?: (if (hasNoPause) true else null) ?: settingsManager.useNoPause
        useExceptorOff.value = currentAppConfig.useExceptorOff ?: (if (hasExceptorOff) true else null) ?: settingsManager.useExceptorOff
    }

    fun assignScript(scriptId: String) {
        scriptManager.assignScriptToApp(packageName, scriptId)
        refreshScripts()
    }

    fun unassignScript(scriptId: String) {
        scriptManager.unassignScriptFromApp(packageName, scriptId)
        refreshScripts()
    }

    private fun updateAppConfigAndModules() {
        settingsManager.setAppLaunchConfig(
            packageName,
            AppLaunchConfig(
                useRuntimeV8 = useRuntimeV8.value,
                useNoPause = useNoPause.value,
                useExceptorOff = useExceptorOff.value,
                useDebugLog = useDebugLog.value
            )
        )

        val currentAssigned = scriptManager.getAssignmentsForApp(packageName)
        currentAssigned.forEach { script ->
            val targetRuntime = if (useRuntimeV8.value) "v8" else script.metadata.runtime
            val targetNoPause = if (useNoPause.value) true else script.metadata.useNoPause
            val targetExceptorOff = if (useExceptorOff.value) true else script.metadata.useExceptorOff

            if (targetRuntime != script.metadata.runtime || targetNoPause != script.metadata.useNoPause || targetExceptorOff != script.metadata.useExceptorOff) {
                scriptManager.updateScriptRuntime(script.id, targetRuntime, targetNoPause, targetExceptorOff, settingsManager)
            }
        }
    }

    fun toggleExceptorOff(enabled: Boolean) {
        useExceptorOff.value = enabled
        updateAppConfigAndModules()
    }

    fun toggleRuntimeV8(enabled: Boolean) {
        useRuntimeV8.value = enabled
        updateAppConfigAndModules()
    }

    fun toggleNoPause(enabled: Boolean) {
        useNoPause.value = enabled
        updateAppConfigAndModules()
    }

    fun toggleDebugLog(enabled: Boolean) {
        useDebugLog.value = enabled
        updateAppConfigAndModules()
    }
}
