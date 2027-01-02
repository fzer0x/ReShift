package ox.fzer0x.snakeloader.xposed

import android.util.Log
import com.google.gson.Gson
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XSharedPreferences
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import io.github.libxposed.api.XposedModule
import ox.fzer0x.snakeloader.spoofer.DeviceProfile
import ox.fzer0x.snakeloader.spoofer.SpooferConfigData

/**
 * Legacy Xposed / LSPosed (API 82) entry point for ReShift.
 * Delegates all spoofing logic to [FingerprintSpooferHook] via a legacy [SpoofHookBackend].
 */
class XposedInit : IXposedHookLoadPackage {

    private val legacyBackend = object : SpoofHookBackend {
        override fun log(priority: Int, message: String, throwable: Throwable?) {
            val level = when (priority) {
                Log.ERROR -> "E"
                Log.WARN -> "W"
                else -> "I"
            }
            val suffix = throwable?.let { ": ${it.message}" } ?: ""
            XposedBridge.log("[ReShift Vector Spoofer] [$level] $message$suffix")
        }

        override fun hookMethod(
            id: String,
            clazz: Class<*>,
            methodName: String,
            parameterTypes: Array<Class<*>>,
            before: (thisObject: Any?, args: Array<Any?>) -> HookDecision
        ) {
            try {
                val hook = object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val decision = before(param.thisObject, param.args ?: emptyArray())
                        if (decision is HookDecision.Return) {
                            param.result = decision.value
                        }
                    }
                }
                val args = arrayOf<Any>(*parameterTypes, hook)
                XposedHelpers.findAndHookMethod(clazz, methodName, *args)
            } catch (_: Throwable) {
            }
        }
    }

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        val packageName = lpparam.packageName ?: return
        val processName = lpparam.processName ?: ""

        if (shouldSkipTarget(packageName, processName)) {
            return
        }

        val classLoader = lpparam.classLoader ?: return

        try {
            val profile = loadProfileForPackage(packageName) ?: return
            XposedBridge.log("[ReShift Vector Spoofer] [API 82] Applying Hardware Spoofer profile '${profile.name}' to $packageName")

            FingerprintSpooferHook.applyHooksWithBackend(classLoader, profile, legacyBackend)
            sendActivationBroadcast(packageName, profile)
        } catch (e: Throwable) {
            XposedBridge.log("[ReShift Vector Spoofer] [API 82] Error applying hooks to $packageName: ${e.message}")
        }
    }

    companion object {
        private val gson = Gson()

        fun shouldSkipTarget(packageName: String?, processName: String? = null): Boolean =
            FingerprintSpooferHook.shouldSkipTarget(packageName, processName)

        fun sendActivationBroadcast(packageName: String, profile: DeviceProfile) =
            FingerprintSpooferHook.sendActivationBroadcast(packageName, profile)

        fun getProfileFromConfig(config: SpooferConfigData?, packageName: String): DeviceProfile? =
            FingerprintSpooferHook.getProfileFromConfig(config, packageName)

        fun loadProfileForPackage(packageName: String, module: XposedModule? = null): DeviceProfile? {
            if (module != null) {
                return FingerprintSpooferHook.loadProfileForApi102(packageName, module)
            }

            // 1. Try XSharedPreferences (LSPosed New-XSharedPreferences / legacy Xposed IPC)
            try {
                val xPref = XSharedPreferences("ox.fzer0x.snakeloader", "spoofer_prefs")
                xPref.reload()

                val configJson = xPref.getString("config_json", null)
                if (!configJson.isNullOrEmpty()) {
                    val config = gson.fromJson(configJson, SpooferConfigData::class.java)
                    if (config != null) {
                        if (!config.isEngineEnabled) return null
                        val profile = getProfileFromConfig(config, packageName)
                        if (profile != null) return profile
                    }
                }
            } catch (t: Throwable) {
                XposedBridge.log("[ReShift Vector Spoofer] XSharedPreferences error: ${t.message}")
            }

            // 2. Try root config path ONLY when running as root
            return FingerprintSpooferHook.loadProfileFromRootConfig(packageName) { msg, tr ->
                XposedBridge.log("[ReShift Vector Spoofer] $msg: ${tr?.message}")
            }
        }
    }
}
