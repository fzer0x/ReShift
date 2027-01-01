package ox.fzer0x.snakeloader.xposed

import android.app.Application
import com.google.gson.Gson
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XSharedPreferences
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import io.github.libxposed.api.XposedModule
import ox.fzer0x.snakeloader.spoofer.DeviceProfile
import ox.fzer0x.snakeloader.spoofer.DeviceSpooferPresets
import ox.fzer0x.snakeloader.spoofer.SpooferActivationReceiver
import ox.fzer0x.snakeloader.spoofer.SpooferConfigData
import java.io.File

/**
 * Xposed / LSPosed Framework Module entry point for ReShift.
 * Standard implementation matching libxposed API 102 module specification.
 */
class XposedInit : IXposedHookLoadPackage {

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        val packageName = lpparam.packageName ?: return
        val processName = lpparam.processName ?: ""

        if (shouldSkipTarget(packageName, processName)) {
            return
        }

        try {
            val profile = loadProfileForPackage(packageName) ?: return
            XposedBridge.log("[ReShift Vector Spoofer] [API 102] Applying Hardware Spoofer profile '${profile.name}' to $packageName")

            FingerprintSpooferHook.applyHooks(lpparam, profile)
            sendActivationBroadcast(packageName, profile)
        } catch (e: Throwable) {
            XposedBridge.log("[ReShift Vector Spoofer] [API 102] Error applying hooks to $packageName: " + e.message)
        }
    }

    companion object {
        private val gson = Gson()
        private const val ROOT_CONFIG_PATH = "/data/adb/reshift/spoofer_config.json"

        private val EXCLUDED_PACKAGES = setOf(
            "android",
            "com.android.systemui",
            "ox.fzer0x.snakeloader",
            "com.android.phone",
            "com.android.providers.settings",
            "com.google.android.webview",
            "com.android.webview"
        )

        /**
         * Shared exclusion guard for both legacy Xposed (API 82) and libxposed (API 102) entry points.
         * Skipping system framework, zygote, webview, and self prevents ART offset & boot crashes.
         */
        fun shouldSkipTarget(packageName: String?, processName: String? = null): Boolean {
            if (packageName.isNullOrBlank()) return true
            if (packageName in EXCLUDED_PACKAGES) return true
            val proc = processName ?: ""
            return proc == "system_server" ||
                proc.contains("zygote", ignoreCase = true) ||
                proc.contains("system", ignoreCase = true)
        }

        fun sendActivationBroadcast(packageName: String, profile: DeviceProfile) {
            try {
                val app = XposedHelpers.callStaticMethod(
                    XposedHelpers.findClass("android.app.ActivityThread", null),
                    "currentApplication"
                ) as? Application

                if (app != null) {
                    SpooferActivationReceiver.sendActivationBroadcast(app, packageName, profile)
                }
            } catch (_: Throwable) { }
        }

        fun getProfileFromConfig(config: SpooferConfigData?, packageName: String): DeviceProfile? {
            if (config == null || !config.isEngineEnabled) return null

            // 1. Per-app package mapping check
            val mappedId = config.packageMappings[packageName]
            if (!mappedId.isNullOrEmpty()) {
                if (mappedId == "DISABLED" || mappedId == "NONE") return null
                val mappedProfile = config.profiles.firstOrNull { it.profileId == mappedId }
                if (mappedProfile != null) return mappedProfile
            }

            // 2. Global active profile check
            val globalId = config.globalProfileId
            if (!globalId.isNullOrEmpty()) {
                val globalProfile = config.profiles.firstOrNull { it.profileId == globalId }
                if (globalProfile != null) return globalProfile
            }

            // 3. Fallback: Default to Pixel 8 Pro preset
            return config.profiles.firstOrNull { it.profileId == DeviceSpooferPresets.PIXEL_8_PRO.profileId }
                ?: config.profiles.firstOrNull()
                ?: DeviceSpooferPresets.PIXEL_8_PRO
        }

        fun loadProfileForPackage(packageName: String, module: XposedModule? = null): DeviceProfile? {
            // 1. Try libxposed API 102 RemotePreferences if running inside a libxposed module context
            if (module != null) {
                try {
                    val remotePrefs = module.getRemotePreferences("spoofer_prefs")
                    val configJson = remotePrefs.getString("config_json", null)
                    if (!configJson.isNullOrEmpty()) {
                        val config = gson.fromJson(configJson, SpooferConfigData::class.java)
                        if (config != null) {
                            if (!config.isEngineEnabled) return null
                            val profile = getProfileFromConfig(config, packageName)
                            if (profile != null) return profile
                        }
                    }
                } catch (t: Throwable) {
                    XposedBridge.log("[ReShift Vector Spoofer] [API 102] RemotePreferences read error: ${t.message}")
                }
            }

            // 2. Try XSharedPreferences (Native LSPosed / Xposed Module IPC)
            try {
                val xPref = XSharedPreferences("ox.fzer0x.snakeloader", "spoofer_prefs")
                xPref.makeWorldReadable()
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

            // 3. Try root config path ONLY when running as root (normal app UIDs cannot read chmod 700 /data/adb/reshift)
            if (android.os.Process.myUid() == 0) {
                try {
                    val file = File(ROOT_CONFIG_PATH)
                    if (file.exists() && file.canRead()) {
                        val json = file.readText()
                        if (json.isNotEmpty()) {
                            val config = gson.fromJson(json, SpooferConfigData::class.java)
                            if (config != null) {
                                if (!config.isEngineEnabled) return null
                                val profile = getProfileFromConfig(config, packageName)
                                if (profile != null) return profile
                            }
                        }
                    }
                } catch (t: Throwable) {
                    XposedBridge.log("[ReShift Vector Spoofer] Error reading $ROOT_CONFIG_PATH: ${t.message}")
                }
            }

            return null
        }
    }
}
