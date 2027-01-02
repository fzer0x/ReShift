package ox.fzer0x.snakeloader.xposed

import android.util.Log
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.HotReloadedParam
import io.github.libxposed.api.XposedModuleInterface.HotReloadingParam
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageLoadedParam
import java.lang.reflect.Method

/**
 * Pure libxposed API 102 entry point for ReShift Hardware Spoofer.
 * Uses [XposedModule.hook] with deterministic hook IDs for atomic hot-reload replacement
 * and never calls legacy `de.robv.android.xposed` APIs.
 */
class LibXposedInit : XposedModule() {

    companion object {
        private const val TAG = "ReShiftVectorSpoofer"
    }

    @Volatile
    private var processName: String = ""

    @Volatile
    private var activePackageName: String? = null

    private val api102Backend = object : SpoofHookBackend {
        override fun log(priority: Int, message: String, throwable: Throwable?) {
            if (throwable != null) {
                this@LibXposedInit.log(priority, TAG, message, throwable)
            } else {
                this@LibXposedInit.log(priority, TAG, message)
            }
        }

        override fun hookMethod(
            id: String,
            clazz: Class<*>,
            methodName: String,
            parameterTypes: Array<Class<*>>,
            before: (thisObject: Any?, args: Array<Any?>) -> HookDecision
        ) {
            val method = findMethodInHierarchy(clazz, methodName, parameterTypes) ?: return
            try {
                this@LibXposedInit.hook(method)
                    .setId(id)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept { chain ->
                        val argsArray = chain.args.toTypedArray()
                        when (val decision = before(chain.thisObject, argsArray)) {
                            is HookDecision.Return -> decision.value
                            HookDecision.Proceed -> chain.proceed()
                        }
                    }
            } catch (t: Throwable) {
                this@LibXposedInit.log(
                    Log.WARN,
                    TAG,
                    "Failed to hook ${clazz.name}#$methodName (id=$id)",
                    t
                )
            }
        }
    }

    override fun onModuleLoaded(param: ModuleLoadedParam) {
        processName = param.processName
    }

    override fun onPackageLoaded(param: PackageLoadedParam) {
        val packageName = param.packageName
        if (FingerprintSpooferHook.shouldSkipTarget(packageName, processName)) {
            return
        }

        if (param.isFirstPackage || activePackageName == null) {
            activePackageName = packageName
        }

        try {
            val profile = FingerprintSpooferHook.loadProfileForApi102(packageName, this) ?: return
            log(Log.INFO, TAG, "[API 102] Applying Hardware Spoofer profile '${profile.name}' to $packageName")

            FingerprintSpooferHook.applyHooksWithBackend(param.defaultClassLoader, profile, api102Backend)
            FingerprintSpooferHook.sendActivationBroadcast(packageName, profile)
        } catch (t: Throwable) {
            log(Log.ERROR, TAG, "[API 102] Error applying hooks to $packageName", t)
        }
    }

    override fun onHotReloading(param: HotReloadingParam): Boolean {
        val packageName = activePackageName ?: processName.substringBefore(':')

        // Update native C++ g_config while this (old) generation still owns libreshift_spoofer_native.so,
        // because ART forbids loading the same .so into a second ClassLoader during hot reload.
        try {
            val extrasJson = param.extras?.getString("config_json")
            val nextProfile = if (!extrasJson.isNullOrEmpty()) {
                FingerprintSpooferHook.loadProfileFromJson(extrasJson, packageName)
            } else {
                FingerprintSpooferHook.loadProfileForApi102(packageName, this)
            }

            if (nextProfile != null && nextProfile.isNativeHooksEnabled) {
                FingerprintSpooferHook.updateNativeConfigIfLoaded(nextProfile, api102Backend)
            } else {
                FingerprintSpooferHook.disableNativeIfLoaded(api102Backend)
            }
        } catch (t: Throwable) {
            log(Log.WARN, TAG, "[API 102] Failed updating native config during onHotReloading", t)
        }

        val state = android.os.Bundle().apply {
            putString("package_name", packageName)
            putBoolean("native_already_loaded", FingerprintSpooferHook.isNativeLoaded)
        }
        param.setSavedInstanceState(state)
        return true
    }

    override fun onHotReloaded(param: HotReloadedParam) {
        processName = param.processName
        val savedBundle = param.savedInstanceState as? android.os.Bundle
        val packageName = savedBundle?.getString("package_name")?.takeIf { it.isNotBlank() }
            ?: (param.savedInstanceState as? String)?.takeIf { it.isNotBlank() }
            ?: param.processName.substringBefore(':')
        val nativeAlreadyLoaded = savedBundle?.getBoolean("native_already_loaded", false) ?: false
        activePackageName = packageName

        if (FingerprintSpooferHook.shouldSkipTarget(packageName, processName)) {
            param.oldHookHandles.forEach { it.unhook() }
            return
        }

        try {
            // Prefer fresh config_json delivered directly via hot-reload extras Bundle
            val extrasJson = param.extras?.getString("config_json")
            val profile = if (!extrasJson.isNullOrEmpty()) {
                FingerprintSpooferHook.loadProfileFromJson(extrasJson, packageName)
            } else {
                FingerprintSpooferHook.loadProfileForApi102(packageName, this)
            }

            if (profile == null) {
                log(Log.INFO, TAG, "[API 102] Hot reload: spoofer disabled for $packageName; unhooking ${param.oldHookHandles.size} hooks")
                param.oldHookHandles.forEach { it.unhook() }
                return
            }

            log(Log.INFO, TAG, "[API 102] Hot reload: re-applying profile '${profile.name}' to $packageName (nativePreUpdated=$nativeAlreadyLoaded)")
            val targetClassLoader = Thread.currentThread().contextClassLoader
                ?: javaClass.classLoader
                ?: ClassLoader.getSystemClassLoader()

            // Re-hooking with identical hook IDs atomically replaces existing hooks in API 102
            FingerprintSpooferHook.applyHooksWithBackend(
                classLoader = targetClassLoader,
                profile = profile,
                backend = api102Backend,
                skipNativeLoad = nativeAlreadyLoaded
            )
        } catch (t: Throwable) {
            log(Log.ERROR, TAG, "[API 102] Error during hot reload for $packageName", t)
        }
    }

    private fun findMethodInHierarchy(
        clazz: Class<*>,
        methodName: String,
        parameterTypes: Array<Class<*>>
    ): Method? {
        var current: Class<*>? = clazz
        while (current != null) {
            try {
                return current.getDeclaredMethod(methodName, *parameterTypes)
            } catch (_: NoSuchMethodException) {
                current = current.superclass
            }
        }
        return null
    }
}
