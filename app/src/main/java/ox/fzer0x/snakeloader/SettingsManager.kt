package ox.fzer0x.snakeloader

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.google.gson.Gson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import ox.fzer0x.snakeloader.ai.LlmPowerConfig
import ox.fzer0x.snakeloader.security.EncryptionManager

data class AppLaunchConfig(
    val useRuntimeV8: Boolean? = null,
    val useNoPause: Boolean? = null,
    val useExceptorOff: Boolean? = null,
    val useDebugLog: Boolean? = null
)

class SettingsManager(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("reshift_settings", Context.MODE_PRIVATE)
    private val encryptionAvailable: Boolean
        get() = EncryptionManager.isAvailable()

    private val _beginnerModeFlow = MutableStateFlow(prefs.getBoolean("is_beginner_mode", true))
    val beginnerModeFlow: StateFlow<Boolean> = _beginnerModeFlow.asStateFlow()

    var isBeginnerMode: Boolean
        get() = _beginnerModeFlow.value
        set(value) {
            prefs.edit().putBoolean("is_beginner_mode", value).apply()
            _beginnerModeFlow.value = value
        }

    private val _onboardingCompletedFlow = MutableStateFlow(prefs.getBoolean("is_onboarding_completed", false))
    val onboardingCompletedFlow: StateFlow<Boolean> = _onboardingCompletedFlow.asStateFlow()

    var isOnboardingCompleted: Boolean
        get() = _onboardingCompletedFlow.value
        set(value) {
            prefs.edit().putBoolean("is_onboarding_completed", value).apply()
            _onboardingCompletedFlow.value = value
        }

    private fun safeEncrypt(value: String): String? {
        if (!encryptionAvailable) return null
        return try {
            EncryptionManager.encrypt(value)
        } catch (e: SecurityException) {
            Log.e("SettingsManager", "Encryption failed; refusing plaintext storage", e)
            null
        }
    }

    var isOverlayEnabled: Boolean
        get() = prefs.getBoolean("is_overlay_enabled", false)
        set(value) = prefs.edit().putBoolean("is_overlay_enabled", value).apply()

    var isLogcatOverlayEnabled: Boolean
        get() = prefs.getBoolean("is_logcat_overlay_enabled", false)
        set(value) = prefs.edit().putBoolean("is_logcat_overlay_enabled", value).apply()

    var isFridaOverlayEnabled: Boolean
        get() = prefs.getBoolean("is_frida_overlay_enabled", false)
        set(value) = prefs.edit().putBoolean("is_frida_overlay_enabled", value).apply()

    var isTrainerOverlayEnabled: Boolean
        get() = prefs.getBoolean("is_trainer_overlay_enabled", false)
        set(value) = prefs.edit().putBoolean("is_trainer_overlay_enabled", value).apply()

    var overlayTextSize: Float
        get() = prefs.getFloat("overlay_text_size", 12f)
        set(value) = prefs.edit().putFloat("overlay_text_size", value).apply()
        
    var overlayOpacity: Float
        get() = prefs.getFloat("overlay_opacity", 0.7f)
        set(value) = prefs.edit().putFloat("overlay_opacity", value).apply()

    var overlayColor: Long
        get() = prefs.getLong("overlay_color", 0xFF00F0FFL)
        set(value) = prefs.edit().putLong("overlay_color", value).apply()

    var isStealthModeEnabled: Boolean
        get() {
            if (prefs.contains("stealth_mode_enabled") && !prefs.contains("stealth_mode_enabled_encrypted")) {
                val oldBoolean = prefs.getBoolean("stealth_mode_enabled", false)
                val encrypted = safeEncrypt(oldBoolean.toString())
                if (encrypted != null) {
                    prefs.edit().putString("stealth_mode_enabled_encrypted", encrypted).remove("stealth_mode_enabled").apply()
                }
                return oldBoolean
            }

            val encrypted = prefs.getString("stealth_mode_enabled_encrypted", null)
            return if (encrypted != null && encryptionAvailable) {
                EncryptionManager.decryptBoolean(encrypted)
            } else {
                prefs.getBoolean("stealth_mode_enabled", false)
            }
        }
        set(value) {
            val encrypted = safeEncrypt(value.toString())
            if (encrypted != null) {
                prefs.edit().putString("stealth_mode_enabled_encrypted", encrypted).remove("stealth_mode_enabled").apply()
            } else {
                prefs.edit().putBoolean("stealth_mode_enabled", value).apply()
            }
        }

    var randomizedBinaryName: String
        get() = getBinaryNameForType("default")
        set(value) = setBinaryNameForType("default", value)

    var randomizedServerName: String
        get() = getBinaryNameForType("server")
        set(value) = setBinaryNameForType("server", value)

    var randomizedInjectName: String
        get() = getBinaryNameForType("inject")
        set(value) = setBinaryNameForType("inject", value)

    var randomizedCliName: String
        get() = getBinaryNameForType("cli")
        set(value) = setBinaryNameForType("cli", value)

    private fun getBinaryNameForType(type: String): String {
        val key = if (type == "default") "randomized_binary_name" else "randomized_${type}_name"
        val encryptedKey = "${key}_encrypted"

        if (prefs.contains(key) && !prefs.contains(encryptedKey)) {
            val oldString = prefs.getString(key, "") ?: ""
            if (oldString.isNotEmpty()) {
                val encrypted = safeEncrypt(oldString)
                if (encrypted != null) {
                    prefs.edit().putString(encryptedKey, encrypted).remove(key).apply()
                }
            }
            return oldString
        }

        val encrypted = prefs.getString(encryptedKey, null)
        return if (encrypted != null && encryptionAvailable) {
            EncryptionManager.decryptOrNull(encrypted) ?: prefs.getString(key, "") ?: ""
        } else {
            prefs.getString(key, "") ?: ""
        }
    }

    private fun setBinaryNameForType(type: String, value: String) {
        val key = if (type == "default") "randomized_binary_name" else "randomized_${type}_name"
        val encryptedKey = "${key}_encrypted"

        val encrypted = safeEncrypt(value)
        if (encrypted != null) {
            prefs.edit().putString(encryptedKey, encrypted).remove(key).apply()
        } else {
            prefs.edit().putString(key, value).apply()
        }
    }

    var randomizedPort: Int
        get() {
            if (prefs.contains("randomized_port") && !prefs.contains("randomized_port_encrypted")) {
                val oldInt = prefs.getInt("randomized_port", 0)
                if (oldInt != 0) {
                    val encrypted = safeEncrypt(oldInt.toString())
                    if (encrypted != null) {
                        prefs.edit().putString("randomized_port_encrypted", encrypted).remove("randomized_port").apply()
                    }
                }
                return oldInt
            }

            val encrypted = prefs.getString("randomized_port_encrypted", null)
            return if (encrypted != null && encryptionAvailable) {
                EncryptionManager.decryptInt(encrypted)
            } else {
                prefs.getInt("randomized_port", 0)
            }
        }
        set(value) {
            val encrypted = safeEncrypt(value.toString())
            if (encrypted != null) {
                prefs.edit().putString("randomized_port_encrypted", encrypted).remove("randomized_port").apply()
            } else {
                prefs.edit().putInt("randomized_port", value).apply()
            }
        }

    var randomizedRpcPort: Int
        get() {
            val encrypted = prefs.getString("randomized_rpc_port_encrypted", null)
            return if (encrypted != null && encryptionAvailable) {
                EncryptionManager.decryptInt(encrypted)
            } else {
                prefs.getInt("randomized_rpc_port", 0)
            }
        }
        set(value) {
            val encrypted = safeEncrypt(value.toString())
            if (encrypted != null) {
                prefs.edit().putString("randomized_rpc_port_encrypted", encrypted).remove("randomized_rpc_port").apply()
            } else {
                prefs.edit().putInt("randomized_rpc_port", value).apply()
            }
        }

    var isIconHidden: Boolean
        get() {
            if (prefs.contains("icon_hidden") && !prefs.contains("icon_hidden_encrypted")) {
                val oldBoolean = prefs.getBoolean("icon_hidden", false)
                val encrypted = safeEncrypt(oldBoolean.toString())
                if (encrypted != null) {
                    prefs.edit().putString("icon_hidden_encrypted", encrypted).remove("icon_hidden").apply()
                }
                return oldBoolean
            }

            val encrypted = prefs.getString("icon_hidden_encrypted", null)
            return if (encrypted != null && encryptionAvailable) {
                EncryptionManager.decryptBoolean(encrypted)
            } else {
                prefs.getBoolean("icon_hidden", false)
            }
        }
        set(value) {
            val encrypted = safeEncrypt(value.toString())
            if (encrypted != null) {
                prefs.edit().putString("icon_hidden_encrypted", encrypted).remove("icon_hidden").apply()
            } else {
                prefs.edit().putBoolean("icon_hidden", value).apply()
            }
        }

    var useExceptorOff: Boolean
        get() = prefs.getBoolean("use_exceptor_off", false)
        set(value) = prefs.edit().putBoolean("use_exceptor_off", value).apply()

    var useRuntimeV8: Boolean
        get() = prefs.getBoolean("use_runtime_v8", true)
        set(value) = prefs.edit().putBoolean("use_runtime_v8", value).apply()

    var useNoPause: Boolean
        get() = prefs.getBoolean("use_no_pause", true)
        set(value) = prefs.edit().putBoolean("use_no_pause", value).apply()

    var useDebugLog: Boolean
        get() = prefs.getBoolean("use_debug_log", false)
        set(value) = prefs.edit().putBoolean("use_debug_log", value).apply()

    fun getAppLaunchConfig(packageName: String): AppLaunchConfig {
        if (packageName.isBlank()) return AppLaunchConfig()
        val json = prefs.getString("app_config_$packageName", null) ?: return AppLaunchConfig()
        return try {
            com.google.gson.Gson().fromJson(json, AppLaunchConfig::class.java) ?: AppLaunchConfig()
        } catch (_: Exception) {
            AppLaunchConfig()
        }
    }

    fun setAppLaunchConfig(packageName: String, config: AppLaunchConfig) {
        if (packageName.isBlank()) return
        try {
            val json = com.google.gson.Gson().toJson(config)
            prefs.edit().putString("app_config_$packageName", json).apply()
        } catch (e: Exception) {
            Log.e("SettingsManager", "Failed to save app launch config for $packageName", e)
        }
    }

    var useUnixAbstractRpc: Boolean
        get() = prefs.getBoolean("use_unix_abstract_rpc", true)
        set(value) = prefs.edit().putBoolean("use_unix_abstract_rpc", value).apply()

    var rpcAbstractSocketName: String
        get() = prefs.getString("rpc_abstract_socket_name", "") ?: ""
        set(value) = prefs.edit().putString("rpc_abstract_socket_name", value).apply()

    var isZygiskEnabled: Boolean
        get() {
            val encrypted = prefs.getString("zygisk_enabled_encrypted", null)
            return if (encrypted != null && encryptionAvailable) {
                EncryptionManager.decryptBoolean(encrypted)
            } else {
                prefs.getBoolean("is_zygisk_enabled", false)
            }
        }
        set(value) {
            val encrypted = safeEncrypt(value.toString())
            if (encrypted != null) {
                prefs.edit().putString("zygisk_enabled_encrypted", encrypted).remove("is_zygisk_enabled").apply()
            } else {
                prefs.edit().putBoolean("is_zygisk_enabled", value).apply()
            }
        }

    var isTelegramDialogDismissed: Boolean
        get() = prefs.getBoolean("telegram_dialog_dismissed", false)
        set(value) = prefs.edit().putBoolean("telegram_dialog_dismissed", value).apply()

    var geminiApiKey: String
        get() {
            val encrypted = prefs.getString("gemini_api_key_encrypted", null)
            if (encrypted != null && encryptionAvailable) {
                return EncryptionManager.decryptOrNull(encrypted) ?: ""
            }
            return ""
        }
        set(value) {
            if (value.isBlank()) {
                prefs.edit().remove("gemini_api_key_encrypted").remove("gemini_api_key").apply()
                return
            }
            // Sensitive API key: never persist in plaintext if Keystore encryption is unavailable
            val encrypted = safeEncrypt(value) ?: throw SecurityException(
                "Cannot store Gemini API key securely: AndroidKeyStore encryption unavailable"
            )
            prefs.edit().putString("gemini_api_key_encrypted", encrypted).remove("gemini_api_key").apply()
        }

    companion object {
        const val DEFAULT_GEMINI_MODEL = "gemini-3.8-flash"
        val SUPPORTED_GEMINI_MODELS = listOf(
            "gemini-3.8-flash" to "Gemini 3.8 Flash",
            "gemini-3.6-flash" to "Gemini 3.6 Flash",
            "gemini-3.5-flash-lite" to "3.5 Flash Lite"
        )

        val OVERLAY_COLOR_PRESETS = listOf(
            0xFF00F0FFL to "Cyber Cyan",
            0xFF00FF66L to "Matrix Green",
            0xFFFF007AL to "Cyber Pink",
            0xFFFF6B00L to "Sunset Amber",
            0xFFFF1744L to "Crimson Red",
            0xFF7C4DFFL to "Deep Violet",
            0xFF00B0FFL to "Ice Blue",
            0xFFFFD700L to "Golden Gold",
            0xFFFFFFFFL to "Pure White"
        )
    }

    var geminiModel: String
        get() {
            val raw = prefs.getString("gemini_model", DEFAULT_GEMINI_MODEL) ?: DEFAULT_GEMINI_MODEL
            val migrated = when {
                raw.startsWith("gemini-1.") || raw.startsWith("gemini-2.") -> DEFAULT_GEMINI_MODEL
                SUPPORTED_GEMINI_MODELS.none { it.first == raw } -> DEFAULT_GEMINI_MODEL
                else -> raw
            }
            if (migrated != raw) {
                prefs.edit().putString("gemini_model", migrated).apply()
            }
            return migrated
        }
        set(value) = prefs.edit().putString("gemini_model", value).apply()

    var aiAutoCorrectionEnabled: Boolean
        get() = prefs.getBoolean("ai_auto_correction_enabled", true)
        set(value) = prefs.edit().putBoolean("ai_auto_correction_enabled", value).apply()

    var aiProvider: String
        get() = prefs.getString("ai_provider", "GEMINI") ?: "GEMINI"
        set(value) = prefs.edit().putString("ai_provider", value).apply()

    var ollamaBaseUrl: String
        get() = prefs.getString("ollama_base_url", "http://127.0.0.1:11434") ?: "http://127.0.0.1:11434"
        set(value) = prefs.edit().putString("ollama_base_url", value).apply()

    var ollamaModel: String
        get() = prefs.getString("ollama_model", "richardyoung/qwen2.5-7b-instruct-abliterated:latest") ?: "richardyoung/qwen2.5-7b-instruct-abliterated:latest"
        set(value) = prefs.edit().putString("ollama_model", value).apply()

    var onDeviceModelPath: String
        get() = prefs.getString("on_device_model_path", "") ?: ""
        set(value) = prefs.edit().putString("on_device_model_path", value).apply()

    var useVulkanGpu: Boolean
        get() = prefs.getBoolean("use_vulkan_gpu", true)
        set(value) = prefs.edit().putBoolean("use_vulkan_gpu", value).apply()

    var useGbnfGrammarConstrainedTooling: Boolean
        get() = prefs.getBoolean("use_gbnf_grammar_constrained_tooling", true)
        set(value) = prefs.edit().putBoolean("use_gbnf_grammar_constrained_tooling", value).apply()

    private val powerConfigGson = Gson()

    private fun loadLlmPowerConfig(): LlmPowerConfig {
        val raw = prefs.getString("llm_power_config_json", null)
        if (raw.isNullOrBlank()) return LlmPowerConfig()
        return runCatching {
            powerConfigGson.fromJson(raw, LlmPowerConfig::class.java) ?: LlmPowerConfig()
        }.getOrElse { e ->
            Log.w("SettingsManager", "Failed to deserialize LlmPowerConfig, using defaults", e)
            LlmPowerConfig()
        }
    }

    private val _llmPowerConfigFlow = MutableStateFlow(loadLlmPowerConfig())
    val llmPowerConfigFlow: StateFlow<LlmPowerConfig> = _llmPowerConfigFlow.asStateFlow()

    var llmPowerConfig: LlmPowerConfig
        get() = _llmPowerConfigFlow.value
        set(value) {
            val serialized = runCatching { powerConfigGson.toJson(value) }.getOrNull()
            if (serialized != null) {
                prefs.edit().putString("llm_power_config_json", serialized).apply()
            }
            _llmPowerConfigFlow.value = value
        }
}
