package ox.fzer0x.snakeloader.xposed

import android.app.Application
import android.content.ContentResolver
import android.content.Context
import android.provider.Settings
import android.util.Log
import com.google.gson.Gson
import io.github.libxposed.api.XposedModule
import ox.fzer0x.snakeloader.spoofer.DeviceProfile
import ox.fzer0x.snakeloader.spoofer.DeviceSpooferPresets
import ox.fzer0x.snakeloader.spoofer.SpooferActivationReceiver
import ox.fzer0x.snakeloader.spoofer.SpooferConfigData
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.NetworkInterface
import java.security.MessageDigest

/**
 * Custom dummy Process returning spoofed command output for shell execution hooks (getprop, cat /proc/cpuinfo).
 */
class SpoofedProcess(private val outputText: String) : Process() {
    override fun getInputStream(): InputStream = outputText.byteInputStream(Charsets.UTF_8)
    override fun getErrorStream(): InputStream = ByteArrayInputStream(ByteArray(0))
    override fun getOutputStream(): OutputStream = ByteArrayOutputStream()
    override fun waitFor(): Int = 0
    override fun exitValue(): Int = 0
    override fun destroy() {}
}

/**
 * Decision returned by a hook interceptor before invoking the original method.
 */
internal sealed class HookDecision {
    data object Proceed : HookDecision()
    data class Return(val value: Any?) : HookDecision()
}

/**
 * Framework-agnostic hooking backend so [FingerprintSpooferHook] works cleanly under both
 * libxposed API 102 (which forbids calling legacy `de.robv.android.xposed` APIs) and legacy API 82.
 */
internal interface SpoofHookBackend {
    fun log(priority: Int, message: String, throwable: Throwable? = null)

    fun hookMethod(
        id: String,
        clazz: Class<*>,
        methodName: String,
        parameterTypes: Array<Class<*>>,
        before: (thisObject: Any?, args: Array<Any?>) -> HookDecision
    )
}

/**
 * Executes comprehensive low-level ART method, field, NDK native library, and shell execution hooks
 * for target process space without hard-depending on legacy `de.robv.android.xposed` classes.
 */
object FingerprintSpooferHook {

    private const val TAG = "ReShiftVectorSpoofer"
    internal const val ROOT_CONFIG_PATH = "/data/adb/reshift/spoofer_config.json"

    private val gson = Gson()

    private val EXCLUDED_PACKAGES = setOf(
        "android",
        "com.android.systemui",
        "ox.fzer0x.snakeloader",
        "com.android.phone",
        "com.android.providers.settings",
        "com.google.android.webview",
        "com.android.webview"
    )

    @JvmStatic
    private external fun initNativeSpoofer(
        brand: String,
        manufacturer: String,
        model: String,
        product: String,
        device: String,
        board: String,
        hardware: String,
        fingerprint: String,
        serial: String,
        releaseVersion: String,
        sdkInt: Int,
        securityPatch: String,
        glVendor: String,
        glRenderer: String,
        spoofGpu: Boolean,
        hideProcAndRoot: Boolean,
        spoofVerifiedBoot: Boolean
    )

    @JvmStatic
    private external fun disableNativeSpoofer()

    @JvmStatic
    external fun nativeDobbyGetVersion(): String

    @JvmStatic
    external fun nativeDobbyPatchCode(moduleName: String, rva: Long, patchBytes: ByteArray): Boolean

    @Volatile
    private var isNativeLibLoaded = false

    val isNativeLoaded: Boolean
        get() = isNativeLibLoaded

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

    fun loadProfileFromJson(configJson: String?, packageName: String): DeviceProfile? {
        if (configJson.isNullOrEmpty()) return null
        return try {
            val config = gson.fromJson(configJson, SpooferConfigData::class.java)
            if (config == null || !config.isEngineEnabled) null
            else getProfileFromConfig(config, packageName)
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Pure libxposed API 102 profile loader using [XposedModule.getRemotePreferences] (and root fallback if UID 0).
     * Never touches legacy `de.robv.android.xposed` classes.
     */
    fun loadProfileForApi102(packageName: String, module: XposedModule): DeviceProfile? {
        try {
            val remotePrefs = module.getRemotePreferences("spoofer_prefs")
            val configJson = remotePrefs.getString("config_json", null)
            if (!configJson.isNullOrEmpty()) {
                val config = gson.fromJson(configJson, SpooferConfigData::class.java)
                if (config != null) {
                    if (!config.isEngineEnabled) return null
                    return getProfileFromConfig(config, packageName)
                }
            }
        } catch (t: Throwable) {
            module.log(Log.WARN, TAG, "RemotePreferences read error for $packageName", t)
        }

        return loadProfileFromRootConfig(packageName) { msg, tr ->
            module.log(Log.WARN, TAG, msg, tr)
        }
    }

    internal fun loadProfileFromRootConfig(
        packageName: String,
        logger: (String, Throwable?) -> Unit
    ): DeviceProfile? {
        if (android.os.Process.myUid() != 0) return null
        return try {
            val file = File(ROOT_CONFIG_PATH)
            if (file.exists() && file.canRead()) {
                val json = file.readText()
                if (json.isNotEmpty()) {
                    val config = gson.fromJson(json, SpooferConfigData::class.java)
                    if (config != null) {
                        if (!config.isEngineEnabled) return null
                        return getProfileFromConfig(config, packageName)
                    }
                }
            }
            null
        } catch (t: Throwable) {
            logger("Error reading $ROOT_CONFIG_PATH", t)
            null
        }
    }

    fun sendActivationBroadcast(packageName: String, profile: DeviceProfile) {
        try {
            val activityThreadClass = Class.forName("android.app.ActivityThread")
            val currentAppMethod = activityThreadClass.getDeclaredMethod("currentApplication")
            val app = currentAppMethod.invoke(null) as? Application
            if (app != null) {
                SpooferActivationReceiver.sendActivationBroadcast(app, packageName, profile)
            }
        } catch (_: Throwable) {
        }
    }

    internal fun updateNativeConfigIfLoaded(profile: DeviceProfile, backend: SpoofHookBackend) {
        if (!isNativeLibLoaded) return
        try {
            initNativeSpoofer(
                profile.brand,
                profile.manufacturer,
                profile.model,
                profile.product,
                profile.device,
                profile.board,
                profile.hardware,
                profile.fingerprint,
                profile.serial,
                profile.releaseVersion,
                profile.sdkInt,
                profile.securityPatch,
                profile.glVendor,
                profile.glRenderer,
                profile.isNativeGpuSpoofEnabled,
                profile.isProcAndRootHidingEnabled,
                profile.isVerifiedBootSpoofEnabled
            )
            backend.log(Log.INFO, "Native Spoofer 2.0 updated for '${profile.name}' (${profile.brand} ${profile.model})")
        } catch (t: Throwable) {
            backend.log(Log.ERROR, "updateNativeConfigIfLoaded failed", t)
        }
    }

    internal fun disableNativeIfLoaded(backend: SpoofHookBackend) {
        if (!isNativeLibLoaded) return
        try {
            disableNativeSpoofer()
            backend.log(Log.INFO, "Native Spoofer 2.0 deactivated on hot reload")
        } catch (t: Throwable) {
            backend.log(Log.WARN, "disableNativeSpoofer failed", t)
        }
    }

    private fun tryLoadAndConfigureNativeLibrary(profile: DeviceProfile, backend: SpoofHookBackend) {
        if (!isNativeLibLoaded) {
            try {
                System.loadLibrary("reshift_spoofer_native")
                isNativeLibLoaded = true
            } catch (t: Throwable) {
                backend.log(Log.WARN, "Native library libreshift_spoofer_native.so could not be loaded (continuing with Java hooks only)", t)
                return
            }
        }
        updateNativeConfigIfLoaded(profile, backend)
    }

    internal fun applyHooksWithBackend(
        classLoader: ClassLoader,
        profile: DeviceProfile,
        backend: SpoofHookBackend,
        skipNativeLoad: Boolean = false
    ) {
        if (profile.isNativeHooksEnabled) {
            if (!skipNativeLoad) {
                tryLoadAndConfigureNativeLibrary(profile, backend)
            }
        } else {
            disableNativeIfLoaded(backend)
            backend.log(Log.INFO, "Java-Only Mode active: skipping libreshift_spoofer_native.so")
        }
        hookBuildFieldsAndMethods(classLoader, profile, backend)
        hookSystemProperties(classLoader, profile, backend)
        hookSettingsProviders(classLoader, profile, backend)
        hookTelephonyManager(classLoader, profile, backend)
        hookWifiAndNetwork(classLoader, profile, backend)
        if (profile.isWidevineSpoofEnabled) {
            hookMediaDrm(classLoader, profile, backend)
        }
        hookAdvertisingAndGsfId(classLoader, profile, backend)
        if (profile.isNativeGpuSpoofEnabled) {
            hookOpenGL(classLoader, profile, backend)
        }
        hookProcessExecution(classLoader, profile, backend)
    }

    /**
     * Parses `brand/product/device:release/id/incremental:type/tags` reliably.
     */
    internal data class ParsedFingerprint(
        val buildId: String,
        val incremental: String,
        val buildType: String,
        val buildTags: String
    )

    internal fun parseFingerprint(fingerprint: String): ParsedFingerprint {
        val colonParts = fingerprint.split(":")
        val middleParts = colonParts.getOrNull(1)?.split("/") ?: emptyList()
        val tailParts = colonParts.getOrNull(2)?.split("/") ?: emptyList()

        val buildId = middleParts.getOrNull(1)?.takeIf { it.isNotBlank() } ?: "UD1A.230803.041"
        val incremental = middleParts.getOrNull(2)?.takeIf { it.isNotBlank() } ?: "10822088"
        val buildType = tailParts.getOrNull(0)?.takeIf { it.isNotBlank() } ?: "user"
        val buildTags = tailParts.getOrNull(1)?.takeIf { it.isNotBlank() } ?: "release-keys"
        return ParsedFingerprint(buildId, incremental, buildType, buildTags)
    }

    private fun hookBuildFieldsAndMethods(
        classLoader: ClassLoader,
        profile: DeviceProfile,
        backend: SpoofHookBackend
    ) {
        try {
            val buildClass = findClassOrNull("android.os.Build", classLoader) ?: return
            val parsed = parseFingerprint(profile.fingerprint)

            setStaticFieldSafe(buildClass, "BRAND", profile.brand)
            setStaticFieldSafe(buildClass, "MANUFACTURER", profile.manufacturer)
            setStaticFieldSafe(buildClass, "MODEL", profile.model)
            setStaticFieldSafe(buildClass, "PRODUCT", profile.product)
            setStaticFieldSafe(buildClass, "DEVICE", profile.device)
            setStaticFieldSafe(buildClass, "BOARD", profile.board)
            setStaticFieldSafe(buildClass, "HARDWARE", profile.hardware)
            setStaticFieldSafe(buildClass, "FINGERPRINT", profile.fingerprint)
            setStaticFieldSafe(buildClass, "SERIAL", profile.serial)
            setStaticFieldSafe(buildClass, "BOOTLOADER", profile.board)
            setStaticFieldSafe(buildClass, "RADIO", profile.board)
            setStaticFieldSafe(buildClass, "ID", parsed.buildId)
            setStaticFieldSafe(buildClass, "DISPLAY", parsed.buildId)
            if (profile.isVerifiedBootSpoofEnabled) {
                setStaticFieldSafe(buildClass, "TYPE", "user")
                setStaticFieldSafe(buildClass, "TAGS", "release-keys")
            } else {
                setStaticFieldSafe(buildClass, "TYPE", parsed.buildType)
                setStaticFieldSafe(buildClass, "TAGS", parsed.buildTags)
            }

            val isQcom = isQualcommProfile(profile)
            setStaticFieldSafe(buildClass, "SOC_MANUFACTURER", if (isQcom) "Qualcomm" else profile.manufacturer)
            setStaticFieldSafe(buildClass, "SOC_MODEL", profile.board)

            val versionClass = findClassOrNull("android.os.Build\$VERSION", classLoader)
            if (versionClass != null) {
                setStaticFieldSafe(versionClass, "RELEASE", profile.releaseVersion)
                setStaticFieldSafe(versionClass, "SECURITY_PATCH", profile.securityPatch)
                setStaticFieldSafe(versionClass, "INCREMENTAL", parsed.incremental)
            }

            backend.hookMethod("build.getSerial", buildClass, "getSerial", emptyArray()) { _, _ ->
                HookDecision.Return(profile.serial)
            }
            backend.hookMethod("build.getRadioVersion", buildClass, "getRadioVersion", emptyArray()) { _, _ ->
                HookDecision.Return(profile.board)
            }
        } catch (t: Throwable) {
            backend.log(Log.ERROR, "Error hooking Build fields/methods", t)
        }
    }

    private fun hookSystemProperties(
        classLoader: ClassLoader,
        profile: DeviceProfile,
        backend: SpoofHookBackend
    ) {
        try {
            val sysPropClass = findClassOrNull("android.os.SystemProperties", classLoader) ?: return
            val stringInterceptor: (Any?, Array<Any?>) -> HookDecision = { _, args ->
                val key = args.getOrNull(0) as? String
                val spoofed = if (key != null) getSpoofedSysPropValue(key, profile) else null
                if (spoofed != null) HookDecision.Return(spoofed) else HookDecision.Proceed
            }

            backend.hookMethod("sysprop.get.1", sysPropClass, "get", arrayOf(String::class.java), stringInterceptor)
            backend.hookMethod("sysprop.get.2", sysPropClass, "get", arrayOf(String::class.java, String::class.java), stringInterceptor)

            backend.hookMethod(
                "sysprop.getInt",
                sysPropClass,
                "getInt",
                arrayOf(String::class.java, Int::class.javaPrimitiveType!!)
            ) { _, args ->
                val key = args.getOrNull(0) as? String ?: return@hookMethod HookDecision.Proceed
                val spoofed = getSpoofedSysPropValue(key, profile)?.toIntOrNull()
                if (spoofed != null) HookDecision.Return(spoofed) else HookDecision.Proceed
            }

            backend.hookMethod(
                "sysprop.getLong",
                sysPropClass,
                "getLong",
                arrayOf(String::class.java, Long::class.javaPrimitiveType!!)
            ) { _, args ->
                val key = args.getOrNull(0) as? String ?: return@hookMethod HookDecision.Proceed
                val spoofed = getSpoofedSysPropValue(key, profile)?.toLongOrNull()
                if (spoofed != null) HookDecision.Return(spoofed) else HookDecision.Proceed
            }

            backend.hookMethod(
                "sysprop.getBoolean",
                sysPropClass,
                "getBoolean",
                arrayOf(String::class.java, Boolean::class.javaPrimitiveType!!)
            ) { _, args ->
                val key = args.getOrNull(0) as? String ?: return@hookMethod HookDecision.Proceed
                val spoofed = getSpoofedSysPropValue(key, profile)?.lowercase() ?: return@hookMethod HookDecision.Proceed
                when (spoofed) {
                    "1", "y", "yes", "true", "on" -> HookDecision.Return(true)
                    "0", "n", "no", "false", "off" -> HookDecision.Return(false)
                    else -> HookDecision.Proceed
                }
            }
        } catch (t: Throwable) {
            backend.log(Log.ERROR, "Error hooking SystemProperties", t)
        }
    }

    private fun isQualcommProfile(profile: DeviceProfile): Boolean {
        val hw = profile.hardware.lowercase()
        val board = profile.board.lowercase()
        return hw.contains("qcom") ||
            board.contains("kalama") ||
            board.contains("pineapple") ||
            board.contains("shennong")
    }

    /**
     * Kept in strict 1:1 parity with `get_spoofed_value()` in `spoofer-native.cpp`.
     */
    fun getSpoofedSysPropValue(key: String, profile: DeviceProfile): String? {
        if (key.isEmpty()) return null
        val k = key.lowercase().trim()

        if (profile.isVerifiedBootSpoofEnabled) {
            when {
                k == "ro.boot.verifiedbootstate" -> return "green"
                k == "ro.boot.flash.locked" -> return "1"
                k == "ro.boot.vbmeta.device_state" -> return "locked"
                k == "ro.boot.veritymode" -> return "enforcing"
                k == "ro.boot.warranty_bit" || k == "ro.warranty_bit" -> return "0"
                k == "ro.debuggable" || k == "ro.boot.qemu" -> return "0"
                k == "ro.secure" -> return "1"
                k == "sys.oem_unlock_allowed" -> return "0"
                k == "ro.build.tags" || (k.startsWith("ro.") && k.endsWith(".build.tags")) -> return "release-keys"
                k == "ro.build.type" || (k.startsWith("ro.") && k.endsWith(".build.type")) -> return "user"
            }
        }

        val socManufacturer = if (isQualcommProfile(profile)) "Qualcomm" else profile.manufacturer
        val isProductProp = k.startsWith("ro.product.") || (k.startsWith("ro.") && k.contains(".product."))
        val isBuildProp = k.startsWith("ro.build.") || (k.startsWith("ro.") && k.contains(".build."))
        val parsedFp = parseFingerprint(profile.fingerprint)

        return when {
            (isProductProp && k.endsWith(".model")) || k == "ro.product.marketname" -> profile.model
            isProductProp && k.endsWith(".brand") -> profile.brand
            isProductProp && k.endsWith(".manufacturer") -> profile.manufacturer
            isProductProp && k.endsWith(".device") -> profile.device
            isProductProp && k.endsWith(".name") -> profile.product
            k == "ro.product.board" || k == "ro.board.platform" || k == "ro.mediatek.platform" || k == "ro.bootloader" -> profile.board
            k == "ro.hardware" || k == "ro.boot.hardware" || k == "ro.chipname" || k == "ro.hardware.keystore" -> profile.hardware
            isBuildProp && k.endsWith(".fingerprint") -> profile.fingerprint
            k == "ro.build.id" || k == "ro.build.display.id" || (isBuildProp && k.endsWith(".build.id")) -> parsedFp.buildId
            isBuildProp && k.endsWith(".version.incremental") -> parsedFp.incremental
            k == "ro.serialno" || k == "ro.boot.serialno" || k == "ro.ril.oem.imei" -> profile.serial
            isBuildProp && k.endsWith(".version.release") -> profile.releaseVersion
            isBuildProp && k.endsWith(".version.sdk") -> profile.sdkInt.toString()
            isBuildProp && k.endsWith(".version.security_patch") -> profile.securityPatch
            k == "ro.soc.manufacturer" -> socManufacturer
            k == "ro.soc.model" -> profile.board
            k == "ro.miui.ui.version.name" || k == "ro.build.version.oppo" || k == "ro.build.version.oneplus" -> ""
            else -> null
        }
    }

    private fun hookProcessExecution(
        classLoader: ClassLoader,
        profile: DeviceProfile,
        backend: SpoofHookBackend
    ) {
        try {
            val processBuilderClass = findClassOrNull("java.lang.ProcessBuilder", classLoader)
            if (processBuilderClass != null) {
                backend.hookMethod("proc.pb.start", processBuilderClass, "start", emptyArray()) { thisObj, _ ->
                    val pb = thisObj as? ProcessBuilder ?: return@hookMethod HookDecision.Proceed
                    val command = pb.command() ?: return@hookMethod HookDecision.Proceed
                    val spoofedProc = checkAndInterceptCommand(command, profile)
                    if (spoofedProc != null) HookDecision.Return(spoofedProc) else HookDecision.Proceed
                }
            }

            val runtimeClass = findClassOrNull("java.lang.Runtime", classLoader)
            if (runtimeClass != null) {
                val execInterceptor: (Any?, Array<Any?>) -> HookDecision = { _, args ->
                    val firstArg = args.firstOrNull()
                    val commandList = when (firstArg) {
                        is Array<*> -> firstArg.filterIsInstance<String>()
                        is String -> firstArg.trim().split("\\s+".toRegex())
                        else -> emptyList()
                    }
                    val spoofedProc = checkAndInterceptCommand(commandList, profile)
                    if (spoofedProc != null) HookDecision.Return(spoofedProc) else HookDecision.Proceed
                }

                backend.hookMethod("proc.rt.exec.arr", runtimeClass, "exec", arrayOf(Array<String>::class.java), execInterceptor)
                backend.hookMethod("proc.rt.exec.str", runtimeClass, "exec", arrayOf(String::class.java), execInterceptor)
                backend.hookMethod("proc.rt.exec.arr.env", runtimeClass, "exec", arrayOf(Array<String>::class.java, Array<String>::class.java), execInterceptor)
                backend.hookMethod("proc.rt.exec.arr.env.dir", runtimeClass, "exec", arrayOf(Array<String>::class.java, Array<String>::class.java, File::class.java), execInterceptor)
                backend.hookMethod("proc.rt.exec.str.env.dir", runtimeClass, "exec", arrayOf(String::class.java, Array<String>::class.java, File::class.java), execInterceptor)
            }
        } catch (t: Throwable) {
            backend.log(Log.ERROR, "Error hooking Process execution", t)
        }
    }

    private fun checkAndInterceptCommand(command: List<String>, profile: DeviceProfile): Process? {
        if (command.isEmpty()) return null
        val cmdString = command.joinToString(" ").lowercase()

        if (cmdString.contains("getprop")) {
            val getpropIndex = command.indexOfFirst { it.endsWith("getprop", ignoreCase = true) }
            val key = if (getpropIndex >= 0) command.getOrNull(getpropIndex + 1) else command.getOrNull(1)
            if (!key.isNullOrEmpty()) {
                val spoofedVal = getSpoofedSysPropValue(key, profile)
                if (spoofedVal != null) {
                    return SpoofedProcess("$spoofedVal\n")
                }
            } else {
                val getpropOutput = StringBuilder().apply {
                    append("[ro.product.model]: [${profile.model}]\n")
                    append("[ro.product.brand]: [${profile.brand}]\n")
                    append("[ro.product.manufacturer]: [${profile.manufacturer}]\n")
                    append("[ro.product.device]: [${profile.device}]\n")
                    append("[ro.product.name]: [${profile.product}]\n")
                    append("[ro.product.board]: [${profile.board}]\n")
                    append("[ro.hardware]: [${profile.hardware}]\n")
                    append("[ro.build.fingerprint]: [${profile.fingerprint}]\n")
                    append("[ro.serialno]: [${profile.serial}]\n")
                    append("[ro.build.version.release]: [${profile.releaseVersion}]\n")
                    append("[ro.build.version.sdk]: [${profile.sdkInt}]\n")
                    append("[ro.build.version.security_patch]: [${profile.securityPatch}]\n")
                    if (profile.isVerifiedBootSpoofEnabled) {
                        append("[ro.boot.verifiedbootstate]: [green]\n")
                        append("[ro.boot.flash.locked]: [1]\n")
                        append("[ro.boot.vbmeta.device_state]: [locked]\n")
                        append("[ro.build.tags]: [release-keys]\n")
                        append("[ro.build.type]: [user]\n")
                    }
                }.toString()
                return SpoofedProcess(getpropOutput)
            }
        }

        if (cmdString.contains("cpuinfo_max_freq") || cmdString.contains("scaling_max_freq")) {
            return SpoofedProcess("2840000\n")
        }
        if (cmdString.contains("cpuinfo_min_freq") || cmdString.contains("scaling_min_freq")) {
            return SpoofedProcess("300000\n")
        }
        if (cmdString.contains("cpuinfo_cur_freq") || cmdString.contains("scaling_cur_freq")) {
            return SpoofedProcess("1800000\n")
        }

        if (cmdString.contains("/proc/cpuinfo") || cmdString == "cat cpuinfo" || cmdString.endsWith("/cpuinfo")) {
            val coreCount = Runtime.getRuntime().availableProcessors().coerceIn(4, 16)
            val cpuInfoOutput = buildString {
                for (i in 0 until coreCount) {
                    append("processor\t: $i\n")
                    append("BogoMIPS\t: 38.40\n")
                    append("Features\t: fp asimd evtstrm aes pmull sha1 sha2 crc32 atomics fphp asimdhp cpuid asimdrdm lrcpc dcpop sha3 asimddp sha512 asimdfhm dib uscat ilrcpc flagm pauth\n")
                    append("CPU implementer\t: 0x41\n")
                    append("CPU architecture: 8\n")
                    append("CPU variant\t: 0x3\n")
                    append("CPU part\t: 0xd47\n")
                    append("CPU revision\t: 1\n\n")
                }
                append("Hardware\t: ${profile.hardware}\n")
                append("Processor\t: ${profile.hardware}\n")
            }
            return SpoofedProcess(cpuInfoOutput)
        }

        return null
    }

    private fun hookSettingsProviders(
        classLoader: ClassLoader,
        profile: DeviceProfile,
        backend: SpoofHookBackend
    ) {
        try {
            val settingsInterceptor: (Any?, Array<Any?>) -> HookDecision = { _, args ->
                when (args.getOrNull(1) as? String) {
                    Settings.Secure.ANDROID_ID -> HookDecision.Return(profile.androidId)
                    "advertising_id", "google_advertising_id" -> HookDecision.Return(profile.advertisingId)
                    "gsf_id" -> HookDecision.Return(profile.gsfId)
                    "device_name", "bluetooth_name" -> HookDecision.Return(profile.model)
                    else -> HookDecision.Proceed
                }
            }

            val classes = listOf(
                "secure" to "android.provider.Settings\$Secure",
                "system" to "android.provider.Settings\$System",
                "global" to "android.provider.Settings\$Global"
            )
            for ((tag, className) in classes) {
                val clazz = findClassOrNull(className, classLoader) ?: continue
                backend.hookMethod(
                    "settings.$tag.getString",
                    clazz,
                    "getString",
                    arrayOf(ContentResolver::class.java, String::class.java),
                    settingsInterceptor
                )
                backend.hookMethod(
                    "settings.$tag.getStringForUser",
                    clazz,
                    "getStringForUser",
                    arrayOf(ContentResolver::class.java, String::class.java, Int::class.javaPrimitiveType!!),
                    settingsInterceptor
                )
            }
        } catch (t: Throwable) {
            backend.log(Log.ERROR, "Error hooking Settings providers", t)
        }
    }

    private fun hookAdvertisingAndGsfId(
        classLoader: ClassLoader,
        profile: DeviceProfile,
        backend: SpoofHookBackend
    ) {
        val infoClass = findClassOrNull("com.google.android.gms.ads.identifier.AdvertisingIdClient\$Info", classLoader)
        if (infoClass != null) {
            backend.hookMethod("ads.info.getId", infoClass, "getId", emptyArray()) { _, _ ->
                HookDecision.Return(profile.advertisingId)
            }
        }

        val adClientClass = findClassOrNull("com.google.android.gms.ads.identifier.AdvertisingIdClient", classLoader)
        if (adClientClass != null && infoClass != null) {
            backend.hookMethod(
                "ads.client.getAdvertisingIdInfo",
                adClientClass,
                "getAdvertisingIdInfo",
                arrayOf(Context::class.java)
            ) { _, _ ->
                try {
                    val ctor = infoClass.getDeclaredConstructor(String::class.java, Boolean::class.javaPrimitiveType)
                    ctor.isAccessible = true
                    HookDecision.Return(ctor.newInstance(profile.advertisingId, false))
                } catch (_: Throwable) {
                    HookDecision.Proceed
                }
            }
        }
    }

    private fun hookTelephonyManager(
        classLoader: ClassLoader,
        profile: DeviceProfile,
        backend: SpoofHookBackend
    ) {
        try {
            val telephonyClass = findClassOrNull("android.telephony.TelephonyManager", classLoader) ?: return
            val intParam = arrayOf<Class<*>>(Int::class.javaPrimitiveType!!)

            val imeiHook: (Any?, Array<Any?>) -> HookDecision = { _, _ -> HookDecision.Return(profile.imei) }
            backend.hookMethod("tel.getDeviceId.0", telephonyClass, "getDeviceId", emptyArray(), imeiHook)
            backend.hookMethod("tel.getDeviceId.1", telephonyClass, "getDeviceId", intParam, imeiHook)
            backend.hookMethod("tel.getImei.0", telephonyClass, "getImei", emptyArray(), imeiHook)
            backend.hookMethod("tel.getImei.1", telephonyClass, "getImei", intParam, imeiHook)
            backend.hookMethod("tel.getMeid.0", telephonyClass, "getMeid", emptyArray(), imeiHook)
            backend.hookMethod("tel.getMeid.1", telephonyClass, "getMeid", intParam, imeiHook)

            val subIdHook: (Any?, Array<Any?>) -> HookDecision = { _, _ -> HookDecision.Return(profile.resolvedImsi) }
            backend.hookMethod("tel.getSubscriberId.0", telephonyClass, "getSubscriberId", emptyArray(), subIdHook)
            backend.hookMethod("tel.getSubscriberId.1", telephonyClass, "getSubscriberId", intParam, subIdHook)

            val simSerialHook: (Any?, Array<Any?>) -> HookDecision = { _, _ -> HookDecision.Return(profile.resolvedSimSerialNumber) }
            backend.hookMethod("tel.getSimSerialNumber.0", telephonyClass, "getSimSerialNumber", emptyArray(), simSerialHook)
            backend.hookMethod("tel.getSimSerialNumber.1", telephonyClass, "getSimSerialNumber", intParam, simSerialHook)

            val phoneNumHook: (Any?, Array<Any?>) -> HookDecision = { _, _ -> HookDecision.Return(profile.resolvedPhoneNumber) }
            backend.hookMethod("tel.getLine1Number.0", telephonyClass, "getLine1Number", emptyArray(), phoneNumHook)
            backend.hookMethod("tel.getLine1Number.1", telephonyClass, "getLine1Number", intParam, phoneNumHook)

            val simOperatorHook: (Any?, Array<Any?>) -> HookDecision = { _, _ -> HookDecision.Return(profile.resolvedSimOperator) }
            backend.hookMethod("tel.getSimOperator.0", telephonyClass, "getSimOperator", emptyArray(), simOperatorHook)
            backend.hookMethod("tel.getSimOperator.1", telephonyClass, "getSimOperator", intParam, simOperatorHook)
            backend.hookMethod("tel.getNetworkOperator.0", telephonyClass, "getNetworkOperator", emptyArray(), simOperatorHook)
            backend.hookMethod("tel.getNetworkOperator.1", telephonyClass, "getNetworkOperator", intParam, simOperatorHook)

            val simOperatorNameHook: (Any?, Array<Any?>) -> HookDecision = { _, _ -> HookDecision.Return(profile.resolvedSimOperatorName) }
            backend.hookMethod("tel.getSimOperatorName.0", telephonyClass, "getSimOperatorName", emptyArray(), simOperatorNameHook)
            backend.hookMethod("tel.getSimOperatorName.1", telephonyClass, "getSimOperatorName", intParam, simOperatorNameHook)
            backend.hookMethod("tel.getNetworkOperatorName.0", telephonyClass, "getNetworkOperatorName", emptyArray(), simOperatorNameHook)
            backend.hookMethod("tel.getNetworkOperatorName.1", telephonyClass, "getNetworkOperatorName", intParam, simOperatorNameHook)

            val countryIsoHook: (Any?, Array<Any?>) -> HookDecision = { _, _ -> HookDecision.Return(profile.resolvedSimCountryIso) }
            backend.hookMethod("tel.getSimCountryIso.0", telephonyClass, "getSimCountryIso", emptyArray(), countryIsoHook)
            backend.hookMethod("tel.getSimCountryIso.1", telephonyClass, "getSimCountryIso", intParam, countryIsoHook)
            backend.hookMethod("tel.getNetworkCountryIso.0", telephonyClass, "getNetworkCountryIso", emptyArray(), countryIsoHook)
            backend.hookMethod("tel.getNetworkCountryIso.1", telephonyClass, "getNetworkCountryIso", intParam, countryIsoHook)
        } catch (t: Throwable) {
            backend.log(Log.ERROR, "Error hooking TelephonyManager", t)
        }
    }

    private fun hookOpenGL(
        classLoader: ClassLoader,
        profile: DeviceProfile,
        backend: SpoofHookBackend
    ) {
        val glHook: (Any?, Array<Any?>) -> HookDecision = { _, args ->
            when (args.lastOrNull() as? Int) {
                0x1F00 -> HookDecision.Return(profile.glVendor) // GL_VENDOR
                0x1F01 -> HookDecision.Return(profile.glRenderer) // GL_RENDERER
                else -> HookDecision.Proceed
            }
        }

        val intParam = arrayOf<Class<*>>(Int::class.javaPrimitiveType!!)
        val glClasses = listOf(
            "gl.impl" to "com.google.android.gles_jni.GLImpl",
            "gl.es10" to "android.opengl.GLES10",
            "gl.es20" to "android.opengl.GLES20",
            "gl.es30" to "android.opengl.GLES30"
        )
        for ((id, className) in glClasses) {
            val clazz = findClassOrNull(className, classLoader) ?: continue
            backend.hookMethod(id, clazz, "glGetString", intParam, glHook)
        }
    }

    private fun hookWifiAndNetwork(
        classLoader: ClassLoader,
        profile: DeviceProfile,
        backend: SpoofHookBackend
    ) {
        try {
            val wifiInfoClass = findClassOrNull("android.net.wifi.WifiInfo", classLoader)
            if (wifiInfoClass != null) {
                backend.hookMethod("wifi.getMacAddress", wifiInfoClass, "getMacAddress", emptyArray()) { _, _ ->
                    HookDecision.Return(profile.macAddress)
                }
            }

            val netIfClass = findClassOrNull("java.net.NetworkInterface", classLoader)
            if (netIfClass != null) {
                backend.hookMethod("net.getHardwareAddress", netIfClass, "getHardwareAddress", emptyArray()) { thisObj, _ ->
                    val netIf = thisObj as? NetworkInterface ?: return@hookMethod HookDecision.Proceed
                    val ifName = netIf.name?.lowercase() ?: return@hookMethod HookDecision.Proceed
                    // Only spoof Wi-Fi/Ethernet interfaces; loopback/cellular interfaces legitimately return null
                    if (ifName.startsWith("wlan") || ifName.startsWith("eth") || ifName.startsWith("p2p")) {
                        val macBytes = parseMacToBytes(profile.macAddress)
                        if (macBytes != null) {
                            return@hookMethod HookDecision.Return(macBytes)
                        }
                    }
                    HookDecision.Proceed
                }
            }
        } catch (t: Throwable) {
            backend.log(Log.ERROR, "Error hooking WifiInfo/NetworkInterface", t)
        }
    }

    private fun hookMediaDrm(
        classLoader: ClassLoader,
        profile: DeviceProfile,
        backend: SpoofHookBackend
    ) {
        try {
            val mediaDrmClass = findClassOrNull("android.media.MediaDrm", classLoader) ?: return
            val drmBytes = deriveWidevineDeviceIdBytes(profile.drmDeviceId)
            val provBytes = deriveWidevineDeviceIdBytes("prov:${profile.drmDeviceId}")

            backend.hookMethod("drm.getPropertyByteArray", mediaDrmClass, "getPropertyByteArray", arrayOf(String::class.java)) { _, args ->
                when (args.getOrNull(0) as? String) {
                    "deviceUniqueId" -> {
                        backend.log(Log.INFO, "Widevine spoofed getPropertyByteArray(deviceUniqueId) -> ${profile.drmDeviceId.take(16)}... (${drmBytes.size}B)")
                        HookDecision.Return(drmBytes.copyOf())
                    }
                    "provisioningUniqueId" -> HookDecision.Return(provBytes.copyOf())
                    else -> HookDecision.Proceed
                }
            }

            backend.hookMethod("drm.getPropertyString", mediaDrmClass, "getPropertyString", arrayOf(String::class.java)) { _, args ->
                when (args.getOrNull(0) as? String) {
                    "deviceUniqueId" -> {
                        backend.log(Log.INFO, "Widevine spoofed getPropertyString(deviceUniqueId) -> ${profile.drmDeviceId.take(16)}...")
                        HookDecision.Return(profile.drmDeviceId)
                    }
                    "securityLevel" -> {
                        backend.log(Log.INFO, "Widevine spoofed getPropertyString(securityLevel) -> ${profile.resolvedWidevineSecurityLevel}")
                        HookDecision.Return(profile.resolvedWidevineSecurityLevel)
                    }
                    "systemId" -> profile.resolvedWidevineSystemId?.let { HookDecision.Return(it) } ?: HookDecision.Proceed
                    else -> HookDecision.Proceed
                }
            }
        } catch (t: Throwable) {
            backend.log(Log.ERROR, "Error hooking MediaDrm", t)
        }
    }

    internal fun deriveWidevineDeviceIdBytes(drmId: String): ByteArray {
        val hex = drmId.trim().removePrefix("0x")
        if (hex.length == 64 && hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
            return ByteArray(32) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
        }
        return try {
            MessageDigest.getInstance("SHA-256").digest(drmId.toByteArray(Charsets.UTF_8))
        } catch (_: Throwable) {
            drmId.toByteArray(Charsets.UTF_8)
        }
    }

    private fun findClassOrNull(className: String, classLoader: ClassLoader): Class<*>? {
        return try {
            Class.forName(className, false, classLoader)
        } catch (_: Throwable) {
            try {
                Class.forName(className)
            } catch (_: Throwable) {
                null
            }
        }
    }

    private fun setStaticFieldSafe(clazz: Class<*>, fieldName: String, value: Any?) {
        try {
            val field = clazz.getDeclaredField(fieldName)
            field.isAccessible = true
            field.set(null, value)
        } catch (_: Throwable) {
        }
    }

    private fun parseMacToBytes(mac: String): ByteArray? {
        return try {
            val parts = mac.split(":")
            if (parts.size != 6) return null
            ByteArray(6) { parts[it].toInt(16).toByte() }
        } catch (_: Throwable) {
            null
        }
    }
}
