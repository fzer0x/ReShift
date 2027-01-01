package ox.fzer0x.snakeloader

import android.content.Context
import android.util.Log
import com.google.gson.Gson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import ox.fzer0x.snakeloader.utils.ShellExecutor
import ox.fzer0x.snakeloader.utils.InputValidator
import java.io.File

data class ZygiskAppEntry(
    val packageName: String,
    val scriptIds: List<String> = emptyList(),
    val scriptPath: String? = null,
    val scriptId: String? = null,
    val allowSubprocesses: Boolean = false
)

data class ZygiskConfig(
    val enabled: Boolean = false,
    val apps: List<ZygiskAppEntry> = emptyList(),
    val globalScriptId: String? = null
)

class ZygiskManager(
    private val context: Context, 
    private val scriptManager: ScriptManager,
    private val settings: SettingsManager
) {
    companion object {
        private const val TAG = "ZygiskManager"
        private const val CONFIG_PATH = "/data/adb/reshift/zygisk_config.json"
        private const val SCRIPTS_ROOT = "/data/adb/reshift/scripts"
        private const val PREFS_NAME = "zygisk_settings"
        private const val KEY_CONFIG = "zygisk_config_json"

        /**
         * Deterministic FNV-1a 32-bit tag for stealth cache filenames.
         * Must stay identical to stealth_tag_for_package() in Zygisk module.cpp.
         */
        fun stealthTagForPackage(packageName: String): String {
            var hash = 2166136261u
            for (b in packageName.toByteArray(Charsets.UTF_8)) {
                hash = hash xor b.toUByte().toUInt()
                hash *= 16777619u
            }
            return hash.toString(16).padStart(8, '0')
        }
    }

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val gson = Gson()
    private val exportScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val exportMutex = Mutex()

    fun getConfig(): ZygiskConfig {
        val json = prefs.getString(KEY_CONFIG, null)
        val config = if (json != null) {
            try {
                gson.fromJson(json, ZygiskConfig::class.java).let { cfg ->
                    val migratedApps = cfg.apps
                        .filter { it.packageName != context.packageName }
                        .map { app ->
                            if (app.scriptId != null && app.scriptIds.isEmpty()) {
                                app.copy(scriptIds = listOf(app.scriptId), scriptId = null)
                            } else app
                        }
                    cfg.copy(apps = migratedApps)
                }
            } catch (e: Exception) {
                ZygiskConfig()
            }
        } else {
            ZygiskConfig()
        }
        
        return if (config.enabled != settings.isZygiskEnabled) {
            config.copy(enabled = settings.isZygiskEnabled)
        } else {
            config
        }
    }

    fun saveConfig(config: ZygiskConfig) {
        val synced = config.copy(enabled = config.enabled)
        settings.isZygiskEnabled = synced.enabled
        val json = gson.toJson(synced)
        prefs.edit().putString(KEY_CONFIG, json).apply()
        exportScope.launch {
            exportMutex.withLock {
                exportToRoot(synced)
            }
        }
    }

    private fun exportToRoot(config: ZygiskConfig) {
        try {
            val stealthConfig = StealthConfigManager(context, settings)
            val rpcPortPreamble = buildString {
                append("globalThis.__RESHIFT_RPC_PORT = ${stealthConfig.getActiveRpcPort()};\n")
                append("globalThis.__RESHIFT_RPC_SOCKET = \"${stealthConfig.getActiveRpcSocketName()}\";\n")
                append("globalThis.__RESHIFT_RPC_USE_UNIX = ${stealthConfig.isUnixAbstractRpcEnabled()};\n")
            }
            val dirMode = if (settings.isStealthModeEnabled) "700" else "755"
            ShellExecutor.execute("mkdir -p $SCRIPTS_ROOT && chmod $dirMode $SCRIPTS_ROOT", useRoot = true)

            Log.d(TAG, "Auto-saving Zygisk config (Enabled: ${config.enabled}) for ${config.apps.size} apps")
            
            val appsWithResolvedPaths = config.apps
                .filter { it.packageName != context.packageName }
                .mapNotNull { entry ->
                if (!InputValidator.validatePackageName(entry.packageName)) {
                    Log.w(TAG, "Skipping export for invalid package name: ${entry.packageName}")
                    return@mapNotNull null
                }
                
                if (entry.scriptIds.isNotEmpty()) {
                    val assignedScripts = scriptManager.getScripts().filter { it.id in entry.scriptIds }
                    
                    if (assignedScripts.isNotEmpty()) {
                        Log.d(TAG, "Syncing ${assignedScripts.size} scripts for ${entry.packageName}")
                        val scriptNames = assignedScripts.joinToString(", ") { it.name }
                        val escapedScriptNames = scriptNames.replace("\\", "\\\\").replace("\"", "\\\"")

                        val fullContent = StringBuilder(rpcPortPreamble)
                        fullContent.append(buildConsoleLogcatBridge(entry.packageName))
                        fullContent.append(
                            "try { console.log(\"Injected ${assignedScripts.size} script(s): $escapedScriptNames\"); } catch (_) {}\n"
                        )
                        assignedScripts.forEach { script ->
                            val content = script.content.replace("\r\n", "\n").trim()
                            fullContent.append("// --- Script: ${script.name} ---\n")
                            fullContent.append(content)
                            fullContent.append("\n\n")
                        }
                        
                        val fileName = "${entry.packageName}_boot.js"
                        val remotePath = "$SCRIPTS_ROOT/$fileName"
                        
                        val tempFile = File(context.cacheDir, fileName)
                        tempFile.writeText(fullContent.toString())
                        
                        ShellExecutor.execute(
                            "cp -f ${tempFile.absolutePath} ${remotePath}.tmp && chmod 600 ${remotePath}.tmp && mv -f ${remotePath}.tmp $remotePath",
                            useRoot = true
                        )
                        tempFile.delete()

                        val appDir = "/data/data/${entry.packageName}"
                        val appCacheDir = "$appDir/cache"
                        val stealthTag = stealthTagForPackage(entry.packageName)
                        val localScriptPath = "$appCacheDir/.sc_${stealthTag}.dat"
                        val localConfigPath = "$appCacheDir/libsc_${stealthTag}.config.so"

                        val gadgetConfig = """
                            {
                              "interaction": {
                                "type": "script",
                                "path": "$localScriptPath",
                                "on_change": "reload"
                              }
                            }
                        """.trimIndent()

                        val configFileName = "${entry.packageName}_boot.config.json"
                        val remoteConfigPath = "$SCRIPTS_ROOT/$configFileName"
                        val tempConfigFile = File(context.cacheDir, configFileName)
                        tempConfigFile.writeText(gadgetConfig)

                        ShellExecutor.execute(
                            "cp -f ${tempConfigFile.absolutePath} ${remoteConfigPath}.tmp && chmod 600 ${remoteConfigPath}.tmp && mv -f ${remoteConfigPath}.tmp $remoteConfigPath",
                            useRoot = true
                        )
                        tempConfigFile.delete()

                        // Stage script + matching libsc_<tag>.config.so atomically into app cache with Toybox-compatible SELinux context
                        ShellExecutor.execute(
                            "APP_OWNER=\$(stat -c '%u:%g' $appDir 2>/dev/null); " +
                                "SECON=\$(ls -dZ $appDir 2>/dev/null | awk '{print \$1}'); " +
                                "[ -z \"\$SECON\" ] && SECON=\"u:object_r:app_data_file:s0\"; " +
                                "mkdir -p $appCacheDir && " +
                                "rm -f $appCacheDir/re_script.js $appCacheDir/re_gadget.so $appCacheDir/re_gadget.config " +
                                "$appCacheDir/.sc_${stealthTag}.cfg $appCacheDir/libsc_${stealthTag}.config && " +
                                "cp -f $remotePath ${localScriptPath}.app.tmp && " +
                                "cp -f $remoteConfigPath ${localConfigPath}.app.tmp && " +
                                "chmod 600 ${localScriptPath}.app.tmp ${localConfigPath}.app.tmp && " +
                                "[ -n \"\$APP_OWNER\" ] && chown \$APP_OWNER $appCacheDir ${localScriptPath}.app.tmp ${localConfigPath}.app.tmp; " +
                                "chcon \"\$SECON\" $appCacheDir ${localScriptPath}.app.tmp ${localConfigPath}.app.tmp 2>/dev/null || true; " +
                                "mv -f ${localScriptPath}.app.tmp $localScriptPath && " +
                                "mv -f ${localConfigPath}.app.tmp $localConfigPath",
                            useRoot = true
                        )

                        entry.copy(scriptPath = remotePath)
                    } else {
                        Log.w(TAG, "No scripts found for ${entry.packageName}; cleaning stale boot artifacts")
                        cleanupStaleAppBootFiles(entry.packageName)
                        entry.copy(scriptPath = null)
                    }
                } else {
                    cleanupStaleAppBootFiles(entry.packageName)
                    entry.copy(scriptPath = null)
                }
            }

            config.globalScriptId?.let { gid ->
                val script = scriptManager.getScripts().find { it.id == gid }
                script?.let {
                    val remotePath = "$SCRIPTS_ROOT/global_boot.js"
                    val tempFile = File(context.cacheDir, "global_boot.js")
                    tempFile.writeText(rpcPortPreamble + buildConsoleLogcatBridge("global") + it.content)
                    ShellExecutor.execute(
                        "cp -f ${tempFile.absolutePath} ${remotePath}.tmp && chmod 600 ${remotePath}.tmp && mv -f ${remotePath}.tmp $remotePath",
                        useRoot = true
                    )
                    tempFile.delete()
                }
            }

            val finalConfig = config.copy(apps = appsWithResolvedPaths, enabled = config.enabled)
            val finalJson = gson.toJson(finalConfig)
            
            val configTempFile = File(context.cacheDir, "zygisk_config.json")
            configTempFile.writeText(finalJson)
            
            ShellExecutor.execute(
                "cp -f ${configTempFile.absolutePath} ${CONFIG_PATH}.tmp && chmod 600 ${CONFIG_PATH}.tmp && mv -f ${CONFIG_PATH}.tmp $CONFIG_PATH",
                useRoot = true
            )
            configTempFile.delete()
            Log.d(TAG, "Zygisk config and scripts exported successfully (Global Enabled: ${finalConfig.enabled})")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to export Zygisk config", e)
        }
    }

    /**
     * Bridges Frida Gadget's console.* output (which normally goes to stdout -> /dev/null on Android)
     * directly to Android logcat via liblog's __android_log_write under the dedicated "ReShiftZygisk" tag.
     */
    private fun buildConsoleLogcatBridge(packageName: String): String {
        val safePkg = packageName.replace("\\", "\\\\").replace("\"", "\\\"")
        return """
            (function() {
                if (globalThis.__RESHIFT_LOGCAT_BRIDGED) return;
                globalThis.__RESHIFT_LOGCAT_BRIDGED = true;
                try {
                    const logWritePtr = (typeof Module.findGlobalExportByName === 'function' ? Module.findGlobalExportByName('__android_log_write') : null)
                        || (typeof Module.findExportByName === 'function' ? Module.findExportByName('liblog.so', '__android_log_write') : null);
                    if (!logWritePtr) return;
                    const __android_log_write = new NativeFunction(logWritePtr, 'int', ['int', 'pointer', 'pointer']);
                    const tagPtr = Memory.allocUtf8String('ReShiftZygisk');
                    const prefix = '[Zygisk][$safePkg] ';
                    const formatArgs = function(args) {
                        return Array.prototype.slice.call(args).map(function(a) {
                            if (typeof a === 'string') return a;
                            if (a instanceof Error) return a.stack || a.message || String(a);
                            try { return JSON.stringify(a); } catch (_) { return String(a); }
                        }).join(' ');
                    };
                    const wrap = function(orig, prio) {
                        return function() {
                            try {
                                const msg = prefix + formatArgs(arguments);
                                __android_log_write(prio, tagPtr, Memory.allocUtf8String(msg));
                            } catch (_) {}
                            if (typeof orig === 'function') {
                                try { orig.apply(console, arguments); } catch (_) {}
                            }
                        };
                    };
                    console.log = wrap(console.log, 4);
                    console.info = wrap(console.info, 4);
                    console.warn = wrap(console.warn, 5);
                    console.error = wrap(console.error, 6);
                    console.debug = wrap(console.debug, 3);
                } catch (_) {}
            })();
        """.trimIndent() + "\n"
    }

    private fun cleanupStaleAppBootFiles(packageName: String) {
        if (!InputValidator.validatePackageName(packageName)) return
        val stealthTag = stealthTagForPackage(packageName)
        val appCacheDir = "/data/data/$packageName/cache"
        ShellExecutor.execute(
            "rm -f $SCRIPTS_ROOT/${packageName}_boot.js " +
                "$SCRIPTS_ROOT/${packageName}_boot.config.json " +
                "$appCacheDir/.sc_${stealthTag}.dat " +
                "$appCacheDir/.sc_${stealthTag}.cfg " +
                "$appCacheDir/libsc_${stealthTag}.config " +
                "$appCacheDir/libsc_${stealthTag}.config.so " +
                "$appCacheDir/re_script.js $appCacheDir/re_gadget.config 2>/dev/null || true",
            useRoot = true
        )
    }

    fun toggleApp(packageName: String, enabled: Boolean) {
        if (packageName == context.packageName) {
            Log.w(TAG, "Cannot add self ($packageName) to Zygisk targets")
            return
        }
        val config = getConfig()
        val newList = if (enabled) {
            if (config.apps.any { it.packageName == packageName }) config.apps
            else config.apps + ZygiskAppEntry(packageName)
        } else {
            exportScope.launch {
                exportMutex.withLock {
                    cleanupStaleAppBootFiles(packageName)
                }
            }
            config.apps.filter { it.packageName != packageName }
        }
        saveConfig(config.copy(apps = newList))
    }

    fun toggleAppScript(packageName: String, scriptId: String) {
        val config = getConfig()
        val newList = config.apps.map { 
            if (it.packageName == packageName) {
                val newScripts = if (scriptId in it.scriptIds) {
                    it.scriptIds.filter { id -> id != scriptId }
                } else {
                    it.scriptIds + scriptId
                }
                it.copy(scriptIds = newScripts)
            } else it
        }
        saveConfig(config.copy(apps = newList))
    }

    fun isAppEnabled(packageName: String): Boolean {
        return getConfig().apps.any { it.packageName == packageName }
    }

    fun setZygiskEnabled(enabled: Boolean) {
        settings.isZygiskEnabled = enabled
        val config = getConfig()
        saveConfig(config.copy(enabled = enabled))
    }
}
