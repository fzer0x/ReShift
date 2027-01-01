package ox.fzer0x.snakeloader.patcher

import com.google.gson.GsonBuilder
import ox.fzer0x.snakeloader.data.PatchPreset
import ox.fzer0x.snakeloader.ui.viewmodels.Il2CppClassData
import ox.fzer0x.snakeloader.ui.viewmodels.Il2CppMethodData
import ox.fzer0x.snakeloader.xposed.FingerprintSpooferHook

/**
 * Generates native Dobby C++ inline hooks, declarative RVA JSON specs, and
 * direct DobbyCodePatch payloads from dumped IL2CPP / UE4 metadata.
 *
 * Targets ReShift's pinned Dobby API (`dobby_enable_near_branch_trampoline`,
 * `DobbyHook`, `DobbyCodePatch`) statically linked into `libreshift_spoofer_native.so`.
 */
object DobbyHookGenerator {

    private val prettyGson = GsonBuilder().setPrettyPrinting().create()

    data class DobbyHookEntry(
        val className: String,
        val methodName: String,
        val moduleName: String,
        val rva: String,
        val pointer: String,
        val returnType: String,
        val params: List<String>,
        val action: String,
        val preset: String,
        val patchBytesHex: String,
        val nearBranch: Boolean = true
    )

    data class DobbyHookProfile(
        val schemaVersion: Int = 1,
        val engine: String = "dobby_static",
        val moduleName: String,
        val className: String,
        val hooks: List<DobbyHookEntry>
    )

    private fun sanitizeIdentifier(raw: String): String {
        return raw.replace(Regex("[^A-Za-z0-9_]"), "_").trim('_').ifEmpty { "target" }
    }

    private fun normalizeRva(offset: String): String {
        val trimmed = offset.trim()
        return when {
            trimmed.isEmpty() -> "0x0"
            trimmed.startsWith("0x", ignoreCase = true) -> trimmed
            else -> "0x$trimmed"
        }
    }

    private fun isValidOffset(offset: String): Boolean {
        val norm = normalizeRva(offset).lowercase()
        return norm != "0x0" && norm != "0x00" && norm.length > 2
    }

    fun generateMethodHookCpp(
        klass: Il2CppClassData,
        method: Il2CppMethodData,
        moduleName: String = "libil2cpp.so"
    ): String {
        val fnName = sanitizeIdentifier("${klass.name}_${method.name}")
        val rva = normalizeRva(method.offset)
        val paramsComment = if (method.params.isEmpty()) "None" else method.params.joinToString(", ")

        return """
            // ReShift Dobby Inline Hook (Zero-Frida)
            // Target: ${klass.fullName}::${method.name}
            // Module: $moduleName | RVA: $rva | Pointer: ${method.pointer}
            // Return: ${method.returnType} | Params: $paramsComment

            #include <cstdint>
            #include <cstring>
            #include <link.h>
            #include <android/log.h>
            #include <dobby.h>

            #define HOOK_TAG "ReShiftHook"
            #define LOGI(...) __android_log_print(ANDROID_LOG_INFO, HOOK_TAG, __VA_ARGS__)

            namespace {

            static uintptr_t find_module_base(const char *name) {
                struct Ctx { const char *name; uintptr_t base; } ctx{name, 0};
                dl_iterate_phdr([](struct dl_phdr_info *info, size_t, void *data) -> int {
                    auto *c = static_cast<Ctx *>(data);
                    if (info->dlpi_name && std::strstr(info->dlpi_name, c->name)) {
                        c->base = static_cast<uintptr_t>(info->dlpi_addr);
                        return 1;
                    }
                    return 0;
                }, &ctx);
                return ctx.base;
            }

            // Adjust signature to match ABI (${method.returnType} ${method.name}($paramsComment))
            using ${fnName}_t = void *(*)(void *self, void *a1, void *a2, void *a3);
            static ${fnName}_t orig_${fnName} = nullptr;

            static void *hook_${fnName}(void *self, void *a1, void *a2, void *a3) {
                LOGI("[+] ${klass.name}::${method.name} called (self=%p)", self);
                void *ret = orig_${fnName}(self, a1, a2, a3);
                LOGI("[+] ${klass.name}::${method.name} returned %p", ret);
                return ret;
            }

            } // namespace

            bool install_hook_${fnName}() {
                uintptr_t base = find_module_base("$moduleName");
                if (base == 0) {
                    LOGI("[-] $moduleName not loaded yet");
                    return false;
                }
                dobby_enable_near_branch_trampoline();
                void *target = reinterpret_cast<void *>(base + $rva);
                int rc = DobbyHook(
                    target,
                    reinterpret_cast<void *>(hook_${fnName}),
                    reinterpret_cast<void **>(&orig_${fnName})
                );
                LOGI("[*] DobbyHook($rva) rc=%d", rc);
                return rc == 0;
            }
        """.trimIndent()
    }

    fun generateClassHookCpp(
        klass: Il2CppClassData,
        moduleName: String = "libil2cpp.so"
    ): String {
        val validMethods = klass.methods.filter { isValidOffset(it.offset) }
        val sb = StringBuilder()
        sb.append("// ReShift Dobby Inline Hook Suite (Zero-Frida)\n")
        sb.append("// Class: ${klass.fullName} | Module: $moduleName | Hookable RVAs: ${validMethods.size}\n\n")
        sb.append("#include <cstdint>\n#include <cstring>\n#include <link.h>\n#include <android/log.h>\n#include <dobby.h>\n\n")
        sb.append("#define HOOK_TAG \"ReShiftHook\"\n")
        sb.append("#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, HOOK_TAG, __VA_ARGS__)\n\n")
        sb.append("static uintptr_t find_module_base(const char *name) {\n")
        sb.append("    struct Ctx { const char *name; uintptr_t base; } ctx{name, 0};\n")
        sb.append("    dl_iterate_phdr([](struct dl_phdr_info *info, size_t, void *data) -> int {\n")
        sb.append("        auto *c = static_cast<Ctx *>(data);\n")
        sb.append("        if (info->dlpi_name && std::strstr(info->dlpi_name, c->name)) {\n")
        sb.append("            c->base = static_cast<uintptr_t>(info->dlpi_addr);\n")
        sb.append("            return 1;\n")
        sb.append("        }\n")
        sb.append("        return 0;\n")
        sb.append("    }, &ctx);\n")
        sb.append("    return ctx.base;\n")
        sb.append("}\n\n")

        validMethods.forEachIndexed { index, method ->
            val rva = normalizeRva(method.offset)
            val id = sanitizeIdentifier("m${index}_${method.name}")
            sb.append("// [$index] ${method.returnType} ${method.name}(${method.params.joinToString(", ")}) @ $rva\n")
            sb.append("static void *(*orig_$id)(void *, void *, void *, void *) = nullptr;\n")
            sb.append("static void *hook_$id(void *self, void *a1, void *a2, void *a3) {\n")
            sb.append("    LOGI(\"[+] [${klass.name}] ${method.name}() self=%p\", self);\n")
            sb.append("    return orig_$id(self, a1, a2, a3);\n")
            sb.append("}\n\n")
        }

        sb.append("void install_class_hooks_${sanitizeIdentifier(klass.name)}() {\n")
        sb.append("    uintptr_t base = find_module_base(\"$moduleName\");\n")
        sb.append("    if (base == 0) return;\n")
        sb.append("    dobby_enable_near_branch_trampoline();\n")
        validMethods.forEachIndexed { index, method ->
            val rva = normalizeRva(method.offset)
            val id = sanitizeIdentifier("m${index}_${method.name}")
            sb.append("    DobbyHook(reinterpret_cast<void *>(base + $rva), reinterpret_cast<void *>(hook_$id), reinterpret_cast<void **>(&orig_$id));\n")
        }
        sb.append("}\n")
        return sb.toString()
    }

    fun generateMethodHookJson(
        klass: Il2CppClassData,
        method: Il2CppMethodData,
        preset: PatchPreset = PatchPreset.RET_TRUE,
        moduleName: String = "libil2cpp.so"
    ): String {
        val action = if (preset.hexBytes.isNotEmpty()) "code_patch" else "inline_hook"
        val profile = DobbyHookProfile(
            moduleName = moduleName,
            className = klass.fullName,
            hooks = listOf(
                DobbyHookEntry(
                    className = klass.fullName,
                    methodName = method.name,
                    moduleName = moduleName,
                    rva = normalizeRva(method.offset),
                    pointer = method.pointer,
                    returnType = method.returnType,
                    params = method.params,
                    action = action,
                    preset = preset.name,
                    patchBytesHex = preset.hexBytes,
                    nearBranch = true
                )
            )
        )
        return prettyGson.toJson(profile)
    }

    fun generateClassHookJson(
        klass: Il2CppClassData,
        moduleName: String = "libil2cpp.so"
    ): String {
        val hooks = klass.methods
            .filter { isValidOffset(it.offset) }
            .map { method ->
                DobbyHookEntry(
                    className = klass.fullName,
                    methodName = method.name,
                    moduleName = moduleName,
                    rva = normalizeRva(method.offset),
                    pointer = method.pointer,
                    returnType = method.returnType,
                    params = method.params,
                    action = "inline_hook",
                    preset = PatchPreset.CUSTOM.name,
                    patchBytesHex = "",
                    nearBranch = true
                )
            }
        return prettyGson.toJson(
            DobbyHookProfile(
                moduleName = moduleName,
                className = klass.fullName,
                hooks = hooks
            )
        )
    }

    /**
     * Parses a hex byte string (with or without spaces) into raw bytes.
     */
    fun hexToBytes(hex: String): ByteArray {
        val clean = hex.replace(Regex("\\s+"), "").removePrefix("0x").removePrefix("0X")
        require(clean.length % 2 == 0 && clean.isNotEmpty()) { "Invalid hex byte string: $hex" }
        return ByteArray(clean.length / 2) { i ->
            clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }

    /**
     * Applies an in-process patch directly via `libreshift_spoofer_native.so`'s DobbyCodePatch bridge.
     * Note: Intended for code running inside the target process context (e.g. Xposed/Zygisk).
     */
    fun applyInProcessPatch(
        moduleName: String,
        rvaHex: String,
        patchBytesHex: String
    ): Result<Boolean> = runCatching {
        val cleanRva = normalizeRva(rvaHex).removePrefix("0x").removePrefix("0X")
        val rva = cleanRva.toLong(16)
        val bytes = hexToBytes(patchBytesHex)
        FingerprintSpooferHook.nativeDobbyPatchCode(moduleName, rva, bytes)
    }

    fun getDobbyVersionSafe(): String {
        return runCatching { FingerprintSpooferHook.nativeDobbyGetVersion() }
            .getOrDefault("unavailable")
    }
}
