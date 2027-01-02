package ox.fzer0x.snakeloader.xposed

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import io.github.libxposed.service.HookedTarget
import io.github.libxposed.service.HotReloadResult
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

data class XposedServiceState(
    val isConnected: Boolean = false,
    val frameworkName: String = "Not connected",
    val frameworkVersion: String = "",
    val apiVersion: Int = 0,
    val supportsApi102: Boolean = false,
    val supportsRemotePrefs: Boolean = false,
    val scopePackages: Set<String> = emptySet(),
    val runningTargets: List<HookedTarget> = emptyList(),
    val isHotReloading: Boolean = false,
    val lastStatusMessage: String? = null
)

/**
 * Manages the libxposed API 102 [XposedService] binder lifecycle, dynamic scope requests
 * ([XposedService.requestScope]), RemotePreferences sync, and hot reload orchestration.
 */
object XposedServiceManager {
    private const val TAG = "XposedServiceManager"
    private const val PREFS_GROUP = "spoofer_prefs"
    private const val KEY_CONFIG_JSON = "config_json"

    private val mainHandler = Handler(Looper.getMainLooper())
    private val initialized = AtomicBoolean(false)

    @Volatile
    private var activeService: XposedService? = null

    @Volatile
    private var pendingConfigJson: String? = null

    private val _state = MutableStateFlow(XposedServiceState())
    val state: StateFlow<XposedServiceState> = _state.asStateFlow()

    fun init() {
        if (!initialized.compareAndSet(false, true)) return
        try {
            XposedServiceHelper.registerListener(object : XposedServiceHelper.OnServiceListener {
                override fun onServiceBind(service: XposedService) {
                    activeService = service
                    Log.i(TAG, "Bound to ${service.frameworkName} ${service.frameworkVersion} (API ${service.apiVersion})")
                    refreshState()
                    pendingConfigJson?.let { json ->
                        if (syncRemotePreferences(json)) {
                            Log.i(TAG, "Flushed pending config to RemotePreferences on service bind")
                        }
                    }
                }

                override fun onServiceDied(service: XposedService) {
                    if (activeService === service) {
                        activeService = null
                        Log.w(TAG, "XposedService disconnected")
                        _state.value = XposedServiceState(lastStatusMessage = "XposedService disconnected")
                    }
                }
            })
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to register XposedServiceHelper listener: ${t.message}")
        }
    }

    fun refreshState() {
        val service = activeService ?: run {
            _state.value = _state.value.copy(
                isConnected = false,
                scopePackages = emptySet(),
                runningTargets = emptyList()
            )
            return
        }

        try {
            val apiVersion = service.apiVersion
            val supportsApi102 = apiVersion >= XposedService.API_102
            val props = service.frameworkProperties
            val supportsRemote = (props and XposedService.PROP_CAP_REMOTE) != 0L
            val scope = try {
                service.scope?.toSet() ?: emptySet()
            } catch (t: Throwable) {
                Log.w(TAG, "getScope failed: ${t.message}")
                emptySet()
            }
            val targets = if (supportsApi102) {
                try {
                    service.runningTargets
                } catch (t: Throwable) {
                    Log.w(TAG, "getRunningTargets failed: ${t.message}")
                    emptyList()
                }
            } else {
                emptyList()
            }

            _state.value = _state.value.copy(
                isConnected = true,
                frameworkName = service.frameworkName ?: "libxposed",
                frameworkVersion = service.frameworkVersion ?: "",
                apiVersion = apiVersion,
                supportsApi102 = supportsApi102,
                supportsRemotePrefs = supportsRemote,
                scopePackages = scope,
                runningTargets = targets
            )
        } catch (t: Throwable) {
            Log.e(TAG, "Error refreshing XposedService state: ${t.message}")
            _state.value = _state.value.copy(lastStatusMessage = "Service error: ${t.message}")
        }
    }

    fun syncRemotePreferences(configJson: String): Boolean {
        pendingConfigJson = configJson
        val service = activeService ?: return false
        return try {
            val supportsRemote = (service.frameworkProperties and XposedService.PROP_CAP_REMOTE) != 0L
            if (!supportsRemote) return false
            val prefs = service.getRemotePreferences(PREFS_GROUP)
            prefs.edit()
                .putString(KEY_CONFIG_JSON, configJson)
                .commit()
        } catch (t: Throwable) {
            Log.w(TAG, "syncRemotePreferences failed: ${t.message}")
            false
        }
    }

    fun requestScope(
        packages: List<String>,
        onResult: ((approved: Boolean, message: String) -> Unit)? = null
    ) {
        val cleaned = packages.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (cleaned.isEmpty()) {
            onResult?.invoke(false, "No packages specified")
            return
        }

        val service = activeService
        if (service == null) {
            val msg = "XposedService not connected. Enable ReShift in LSPosed/libxposed Manager."
            _state.value = _state.value.copy(lastStatusMessage = msg)
            onResult?.invoke(false, msg)
            return
        }

        try {
            service.requestScope(cleaned, object : XposedService.OnScopeEventListener {
                override fun onScopeRequestApproved(approved: MutableList<String>) {
                    mainHandler.post {
                        refreshState()
                        val msg = if (approved.isEmpty()) {
                            "Scope request approved (0 new packages)"
                        } else {
                            "Scope approved: ${approved.joinToString(", ")}"
                        }
                        _state.value = _state.value.copy(lastStatusMessage = msg)
                        onResult?.invoke(true, msg)
                    }
                }

                override fun onScopeRequestFailed(message: String) {
                    mainHandler.post {
                        refreshState()
                        val msg = "Scope request failed: $message"
                        _state.value = _state.value.copy(lastStatusMessage = msg)
                        onResult?.invoke(false, msg)
                    }
                }
            })
        } catch (t: Throwable) {
            val msg = "requestScope error: ${t.message ?: t.javaClass.simpleName}"
            _state.value = _state.value.copy(lastStatusMessage = msg)
            onResult?.invoke(false, msg)
        }
    }

    fun removeScope(
        packages: List<String>,
        onResult: ((success: Boolean, message: String) -> Unit)? = null
    ) {
        val cleaned = packages.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (cleaned.isEmpty()) return

        val service = activeService
        if (service == null) {
            val msg = "XposedService not connected"
            _state.value = _state.value.copy(lastStatusMessage = msg)
            onResult?.invoke(false, msg)
            return
        }

        try {
            service.removeScope(cleaned)
            refreshState()
            val msg = "Removed from scope: ${cleaned.joinToString(", ")}"
            _state.value = _state.value.copy(lastStatusMessage = msg)
            onResult?.invoke(true, msg)
        } catch (t: Throwable) {
            val msg = "removeScope error: ${t.message ?: t.javaClass.simpleName}"
            _state.value = _state.value.copy(lastStatusMessage = msg)
            onResult?.invoke(false, msg)
        }
    }

    fun hotReloadTarget(
        target: HookedTarget,
        extras: Bundle? = null,
        onResult: ((HotReloadResult) -> Unit)? = null
    ) {
        val service = activeService
        if (service == null) {
            val msg = "XposedService not connected"
            _state.value = _state.value.copy(lastStatusMessage = msg)
            onResult?.invoke(HotReloadResult(HotReloadResult.Status.FAILED, msg))
            return
        }
        if (service.apiVersion < XposedService.API_102) {
            val msg = "Hot reload requires libxposed API 102 (current: ${service.apiVersion})"
            _state.value = _state.value.copy(lastStatusMessage = msg)
            onResult?.invoke(HotReloadResult(HotReloadResult.Status.UNSUPPORTED, msg))
            return
        }

        _state.value = _state.value.copy(isHotReloading = true)
        try {
            service.hotReloadModule(target, extras) { reloadedTarget, result ->
                mainHandler.post {
                    _state.value = _state.value.copy(
                        isHotReloading = false,
                        lastStatusMessage = formatHotReloadMessage(reloadedTarget, result)
                    )
                    refreshState()
                    onResult?.invoke(result)
                }
            }
        } catch (t: Throwable) {
            mainHandler.post {
                val msg = "Hot reload error: ${t.message ?: t.javaClass.simpleName}"
                _state.value = _state.value.copy(isHotReloading = false, lastStatusMessage = msg)
                onResult?.invoke(HotReloadResult(HotReloadResult.Status.FAILED, msg))
            }
        }
    }

    fun hotReloadAll(
        packageFilter: Set<String>? = null,
        extras: Bundle? = null,
        onComplete: ((succeeded: Int, total: Int, summary: String) -> Unit)? = null
    ) {
        val service = activeService
        if (service == null) {
            val msg = "XposedService not connected"
            _state.value = _state.value.copy(lastStatusMessage = msg)
            onComplete?.invoke(0, 0, msg)
            return
        }
        if (service.apiVersion < XposedService.API_102) {
            val msg = "Hot reload requires libxposed API 102 (current: ${service.apiVersion})"
            _state.value = _state.value.copy(lastStatusMessage = msg)
            onComplete?.invoke(0, 0, msg)
            return
        }

        refreshState()
        val targets = _state.value.runningTargets.let { all ->
            if (packageFilter.isNullOrEmpty()) all
            else all.filter { target ->
                val procPkg = target.processName.substringBefore(':')
                procPkg in packageFilter
            }
        }

        if (targets.isEmpty()) {
            val msg = "No running hooked targets found for hot reload"
            _state.value = _state.value.copy(lastStatusMessage = msg)
            onComplete?.invoke(0, 0, msg)
            return
        }

        _state.value = _state.value.copy(isHotReloading = true)
        val remaining = AtomicInteger(targets.size)
        val succeeded = AtomicInteger(0)
        val failedDetails = mutableListOf<String>()

        targets.forEach { target ->
            try {
                service.hotReloadModule(target, extras) { reloadedTarget, result ->
                    if (result.status == HotReloadResult.Status.SUCCEEDED) {
                        succeeded.incrementAndGet()
                    } else {
                        synchronized(failedDetails) {
                            val reason = result.message?.let { ": $it" } ?: ""
                            failedDetails.add("${reloadedTarget.processName} (${result.status}$reason)")
                        }
                    }

                    if (remaining.decrementAndGet() == 0) {
                        mainHandler.post {
                            refreshState()
                            val ok = succeeded.get()
                            val total = targets.size
                            val summary = if (failedDetails.isEmpty()) {
                                "Hot reload complete: $ok/$total target(s) updated"
                            } else {
                                "Hot reload: $ok/$total succeeded (${failedDetails.joinToString("; ")})"
                            }
                            _state.value = _state.value.copy(
                                isHotReloading = false,
                                lastStatusMessage = summary
                            )
                            onComplete?.invoke(ok, total, summary)
                        }
                    }
                }
            } catch (t: Throwable) {
                synchronized(failedDetails) {
                    failedDetails.add("${target.processName} (${t.message ?: "error"})")
                }
                if (remaining.decrementAndGet() == 0) {
                    mainHandler.post {
                        refreshState()
                        val ok = succeeded.get()
                        val total = targets.size
                        val summary = "Hot reload: $ok/$total succeeded (${failedDetails.joinToString("; ")})"
                        _state.value = _state.value.copy(
                            isHotReloading = false,
                            lastStatusMessage = summary
                        )
                        onComplete?.invoke(ok, total, summary)
                    }
                }
            }
        }
    }

    fun clearStatusMessage() {
        _state.value = _state.value.copy(lastStatusMessage = null)
    }

    private fun formatHotReloadMessage(target: HookedTarget, result: HotReloadResult): String {
        return when (result.status) {
            HotReloadResult.Status.SUCCEEDED ->
                "Hot reload succeeded for ${target.processName}"
            HotReloadResult.Status.FAILED ->
                "Hot reload failed for ${target.processName}${result.message?.let { ": $it" } ?: " (rejected)"}"
            HotReloadResult.Status.UNSUPPORTED ->
                "Hot reload unsupported for ${target.processName}"
            HotReloadResult.Status.IN_PROGRESS ->
                "Hot reload already in progress for ${target.processName}"
            HotReloadResult.Status.PROCESS_DIED ->
                "Target ${target.processName} died during hot reload"
        }
    }
}
