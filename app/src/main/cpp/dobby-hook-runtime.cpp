#include <android/log.h>
#include <dlfcn.h>
#include <link.h>
#include <fcntl.h>
#include <unistd.h>
#include <sys/stat.h>
#include <dobby.h>

#include <atomic>
#include <cctype>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <elf.h>
#include <memory>
#include <mutex>
#include <shared_mutex>
#include <string>
#include <thread>
#include <unordered_map>
#include <vector>

#define RH_TAG "ReShiftHookRT"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, RH_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, RH_TAG, __VA_ARGS__)

namespace {

struct HookEntry {
    std::string class_name;
    std::string method_name;
    std::string module_name;
    std::string action;
    std::string preset;
    std::string patch_bytes_hex;
    uint64_t rva = 0;
    bool near_branch = true;
};

struct TraceSlot {
    std::string label;
    std::atomic<uint64_t> hits{0};
};

struct ExecRange {
    uintptr_t start = 0;
    uintptr_t end = 0;
};

struct ModuleInfo {
    uintptr_t base = 0;
    std::vector<ExecRange> exec_ranges;
};

static std::shared_mutex g_registry_mutex;
static std::vector<std::unique_ptr<TraceSlot>> g_trace_slots;
static std::unordered_map<uintptr_t, TraceSlot *> g_addr_to_slot;
static std::unordered_map<uintptr_t, std::vector<uint8_t>> g_saved_patches;
static std::once_flag g_near_branch_once;
static std::atomic<bool> g_autoload_started{false};

// Deterministic FNV-1a 32-bit hash matching ZygiskManager.kt & module.cpp
static std::string stealth_tag_for_package(const std::string &pkg_name) {
    uint32_t hash = 2166136261u;
    for (unsigned char c : pkg_name) {
        hash ^= static_cast<uint32_t>(c);
        hash *= 16777619u;
    }
    char buf[16];
    snprintf(buf, sizeof(buf), "%08x", hash);
    return std::string(buf);
}

static std::string read_self_process_name() {
    int fd = open("/proc/self/cmdline", O_RDONLY | O_CLOEXEC);
    if (fd < 0) return "";
    char buf[256] = {0};
    ssize_t n = read(fd, buf, sizeof(buf) - 1);
    close(fd);
    if (n <= 0) return "";
    buf[n] = '\0';
    return std::string(buf);
}

static std::string read_file_text(const char *path) {
    int fd = open(path, O_RDONLY | O_CLOEXEC);
    if (fd < 0) return "";
    struct stat st {};
    if (fstat(fd, &st) != 0 || st.st_size <= 0 || st.st_size > 2 * 1024 * 1024) {
        close(fd);
        return "";
    }
    std::string content(static_cast<size_t>(st.st_size), '\0');
    size_t total = 0;
    while (total < content.size()) {
        ssize_t n = read(fd, content.data() + total, content.size() - total);
        if (n <= 0) {
            if (n < 0 && errno == EINTR) continue;
            break;
        }
        total += static_cast<size_t>(n);
    }
    close(fd);
    content.resize(total);
    return content;
}

static bool parse_u64_hex_or_dec(const std::string &s, uint64_t &out) {
    if (s.empty()) return false;
    int base = (s.rfind("0x", 0) == 0 || s.rfind("0X", 0) == 0) ? 16 : 10;
    char *end = nullptr;
    errno = 0;
    unsigned long long val = strtoull(s.c_str(), &end, base);
    if (errno != 0 || end == s.c_str()) return false;
    out = static_cast<uint64_t>(val);
    return true;
}

static bool hex_to_bytes(const std::string &hex_in, std::vector<uint8_t> &out) {
    std::string clean;
    clean.reserve(hex_in.size());
    for (unsigned char c : hex_in) {
        if (!std::isspace(c)) clean.push_back(static_cast<char>(c));
    }
    if (clean.rfind("0x", 0) == 0 || clean.rfind("0X", 0) == 0) {
        clean.erase(0, 2);
    }
    if (clean.empty() || (clean.size() % 2) != 0) return false;

    out.clear();
    out.reserve(clean.size() / 2);
    for (size_t i = 0; i < clean.size(); i += 2) {
        char pair[3] = {clean[i], clean[i + 1], '\0'};
        char *end = nullptr;
        unsigned long b = strtoul(pair, &end, 16);
        if (end != pair + 2 || b > 0xFF) return false;
        out.push_back(static_cast<uint8_t>(b));
    }
    return true;
}

// Minimal strict JSON cursor for DobbyHookGenerator schema
class JsonCursor {
public:
    explicit JsonCursor(const std::string &src) : s(src), pos(0) {}

    void skip_ws() {
        while (pos < s.size() && (s[pos] == ' ' || s[pos] == '\t' || s[pos] == '\n' || s[pos] == '\r')) {
            ++pos;
        }
    }

    char peek() {
        skip_ws();
        return pos < s.size() ? s[pos] : '\0';
    }

    bool consume(char ch) {
        skip_ws();
        if (pos < s.size() && s[pos] == ch) {
            ++pos;
            return true;
        }
        return false;
    }

    bool parse_string(std::string &out) {
        skip_ws();
        if (!consume('"')) return false;
        out.clear();
        while (pos < s.size()) {
            char c = s[pos++];
            if (c == '"') return true;
            if (c == '\\' && pos < s.size()) {
                char esc = s[pos++];
                switch (esc) {
                    case '"': out.push_back('"'); break;
                    case '\\': out.push_back('\\'); break;
                    case '/': out.push_back('/'); break;
                    case 'n': out.push_back('\n'); break;
                    case 'r': out.push_back('\r'); break;
                    case 't': out.push_back('\t'); break;
                    default: out.push_back(esc); break;
                }
            } else {
                out.push_back(c);
            }
        }
        return false;
    }

    bool parse_bool(bool &out) {
        skip_ws();
        if (s.compare(pos, 4, "true") == 0) {
            pos += 4;
            out = true;
            return true;
        }
        if (s.compare(pos, 5, "false") == 0) {
            pos += 5;
            out = false;
            return true;
        }
        return false;
    }

    bool skip_value(int depth = 0) {
        if (depth > 32) return false;
        char c = peek();
        if (c == '\0') return false;
        if (c == '"') {
            std::string dummy;
            return parse_string(dummy);
        }
        if (c == '{') {
            ++pos;
            if (consume('}')) return true;
            while (true) {
                std::string k;
                if (!parse_string(k) || !consume(':') || !skip_value(depth + 1)) return false;
                if (consume('}')) return true;
                if (!consume(',')) return false;
            }
        }
        if (c == '[') {
            ++pos;
            if (consume(']')) return true;
            while (true) {
                if (!skip_value(depth + 1)) return false;
                if (consume(']')) return true;
                if (!consume(',')) return false;
            }
        }
        if (s.compare(pos, 4, "true") == 0) { pos += 4; return true; }
        if (s.compare(pos, 5, "false") == 0) { pos += 5; return true; }
        if (s.compare(pos, 4, "null") == 0) { pos += 4; return true; }
        size_t start = pos;
        if (pos < s.size() && s[pos] == '-') ++pos;
        while (pos < s.size() && ((s[pos] >= '0' && s[pos] <= '9') || s[pos] == '.' ||
               s[pos] == 'e' || s[pos] == 'E' || s[pos] == '+' || s[pos] == '-')) {
            ++pos;
        }
        return pos > start;
    }

private:
    const std::string &s;
    size_t pos;
};

static bool parse_hook_profile(const std::string &json, std::string &default_module, std::vector<HookEntry> &hooks) {
    hooks.clear();
    default_module = "libil2cpp.so";
    JsonCursor cur(json);
    if (!cur.consume('{')) return false;
    if (cur.consume('}')) return true;

    while (true) {
        std::string key;
        if (!cur.parse_string(key) || !cur.consume(':')) return false;

        if (key == "moduleName") {
            if (!cur.parse_string(default_module)) return false;
        } else if (key == "hooks") {
            if (!cur.consume('[')) return false;
            if (!cur.consume(']')) {
                while (true) {
                    if (!cur.consume('{')) return false;
                    HookEntry entry;
                    std::string rva_str;
                    if (!cur.consume('}')) {
                        while (true) {
                            std::string ekey;
                            if (!cur.parse_string(ekey) || !cur.consume(':')) return false;
                            if (ekey == "className") {
                                if (!cur.parse_string(entry.class_name)) return false;
                            } else if (ekey == "methodName") {
                                if (!cur.parse_string(entry.method_name)) return false;
                            } else if (ekey == "moduleName") {
                                if (!cur.parse_string(entry.module_name)) return false;
                            } else if (ekey == "rva") {
                                if (!cur.parse_string(rva_str)) return false;
                            } else if (ekey == "action") {
                                if (!cur.parse_string(entry.action)) return false;
                            } else if (ekey == "preset") {
                                if (!cur.parse_string(entry.preset)) return false;
                            } else if (ekey == "patchBytesHex") {
                                if (!cur.parse_string(entry.patch_bytes_hex)) return false;
                            } else if (ekey == "nearBranch") {
                                if (!cur.parse_bool(entry.near_branch)) return false;
                            } else {
                                if (!cur.skip_value()) return false;
                            }
                            if (cur.consume('}')) break;
                            if (!cur.consume(',')) return false;
                        }
                    }
                    if (entry.module_name.empty()) entry.module_name = default_module;
                    if (parse_u64_hex_or_dec(rva_str, entry.rva) && entry.rva != 0) {
                        hooks.push_back(std::move(entry));
                    }
                    if (cur.consume(']')) break;
                    if (!cur.consume(',')) return false;
                }
            }
        } else {
            if (!cur.skip_value()) return false;
        }

        if (cur.consume('}')) break;
        if (!cur.consume(',')) return false;
    }
    return true;
}

static bool matches_module_name(const char *dlpi_name, const char *target_name) {
    if (!dlpi_name || !target_name || target_name[0] == '\0') return false;
    if (std::strcmp(dlpi_name, target_name) == 0) return true;
    const char *base = std::strrchr(dlpi_name, '/');
    return std::strcmp(base ? (base + 1) : dlpi_name, target_name) == 0;
}

struct ModuleLookupCtx {
    const char *name;
    ModuleInfo info;
};

static int find_module_cb(struct dl_phdr_info *info, size_t, void *data) {
    auto *ctx = static_cast<ModuleLookupCtx *>(data);
    if (!ctx || !ctx->name || !info || !info->dlpi_name) return 0;
    if (matches_module_name(info->dlpi_name, ctx->name)) {
        ctx->info.base = static_cast<uintptr_t>(info->dlpi_addr);
        ctx->info.exec_ranges.clear();
        for (ElfW(Half) i = 0; i < info->dlpi_phnum; ++i) {
            const auto &ph = info->dlpi_phdr[i];
            if (ph.p_type == PT_LOAD && (ph.p_flags & PF_X) != 0 && ph.p_memsz > 0) {
                uintptr_t start = static_cast<uintptr_t>(info->dlpi_addr) + static_cast<uintptr_t>(ph.p_vaddr);
                uintptr_t end = start + static_cast<uintptr_t>(ph.p_memsz);
                if (end > start) {
                    ctx->info.exec_ranges.push_back(ExecRange{start, end});
                }
            }
        }
        return 1;
    }
    return 0;
}

static ModuleInfo wait_for_module_info(const std::string &module_name, int timeout_ms = 30000) {
    int elapsed = 0;
    while (elapsed <= timeout_ms) {
        ModuleLookupCtx ctx{module_name.c_str(), {}};
        dl_iterate_phdr(find_module_cb, &ctx);
        if (ctx.info.base != 0) return ctx.info;
        usleep(250 * 1000);
        elapsed += 250;
    }
    return {};
}

static bool is_range_executable(const ModuleInfo &mod, uintptr_t addr, size_t len) {
    if (len == 0) return false;
    uintptr_t end = addr + len;
    if (end < addr) return false; // overflow guard
    for (const auto &r : mod.exec_ranges) {
        if (addr >= r.start && end <= r.end) return true;
    }
    return false;
}

static bool is_valid_insn_alignment(uintptr_t addr) {
#if defined(__aarch64__)
    return (addr & 0x3u) == 0;
#else
    (void)addr;
    return true;
#endif
}

static void trace_pre_handler(void *address, DobbyRegisterContext * /* ctx */) {
    std::shared_lock<std::shared_mutex> lock(g_registry_mutex);
    auto it = g_addr_to_slot.find(reinterpret_cast<uintptr_t>(address));
    if (it == g_addr_to_slot.end() || !it->second) return;
    uint64_t count = it->second->hits.fetch_add(1, std::memory_order_relaxed) + 1;
    // Cap log output to avoid spamming logcat in hot game loops
    if (count <= 5 || (count % 100) == 0) {
        LOGI("[TRACE] %s hit #%llu @ %p", it->second->label.c_str(),
             static_cast<unsigned long long>(count), address);
    }
}

static int apply_entries(const std::vector<HookEntry> &hooks) {
    // Group hooks by module so we only poll once per unloaded library
    std::unordered_map<std::string, std::vector<const HookEntry *>> by_module;
    bool enable_near_branch = false;
    for (const auto &entry : hooks) {
        by_module[entry.module_name].push_back(&entry);
        if (entry.near_branch) enable_near_branch = true;
    }

    if (enable_near_branch) {
        std::call_once(g_near_branch_once, []() {
            dobby_enable_near_branch_trampoline();
        });
    }

    int applied = 0;
    for (const auto &pair : by_module) {
        const std::string &module_name = pair.first;
        const auto &entries = pair.second;
        ModuleInfo mod = wait_for_module_info(module_name, 30000);
        if (mod.base == 0) {
            LOGW("Module %s not loaded in time (%zu hook(s) skipped)",
                 module_name.c_str(), entries.size());
            continue;
        }

        for (const HookEntry *entry : entries) {
            std::string label = entry->class_name + "::" + entry->method_name;
            uintptr_t target_addr = mod.base + static_cast<uintptr_t>(entry->rva);
            if (target_addr < mod.base || !is_valid_insn_alignment(target_addr)) {
                LOGW("Invalid or unaligned target %s @ %s+0x%llx",
                     label.c_str(), module_name.c_str(),
                     static_cast<unsigned long long>(entry->rva));
                continue;
            }
            void *target = reinterpret_cast<void *>(target_addr);

            if (entry->action == "code_patch" && !entry->patch_bytes_hex.empty()) {
                std::vector<uint8_t> patch;
                if (!hex_to_bytes(entry->patch_bytes_hex, patch)) {
                    LOGW("Invalid patchBytesHex for %s", label.c_str());
                    continue;
                }
                if (!is_range_executable(mod, target_addr, patch.size())) {
                    LOGW("Patch out of executable segment bounds for %s @ %s+0x%llx (%zu bytes)",
                         label.c_str(), module_name.c_str(),
                         static_cast<unsigned long long>(entry->rva), patch.size());
                    continue;
                }
                {
                    std::unique_lock<std::shared_mutex> lock(g_registry_mutex);
                    if (g_saved_patches.find(target_addr) == g_saved_patches.end()) {
                        std::vector<uint8_t> orig(patch.size());
                        std::memcpy(orig.data(), target, patch.size());
                        g_saved_patches.emplace(target_addr, std::move(orig));
                    }
                }
                int rc = DobbyCodePatch(target, patch.data(), static_cast<uint32_t>(patch.size()));
                if (rc == 0) {
                    ++applied;
                    LOGI("[PATCH] %s @ %s+0x%llx (%zu bytes, %s)",
                         label.c_str(), module_name.c_str(),
                         static_cast<unsigned long long>(entry->rva),
                         patch.size(), entry->preset.c_str());
                } else {
                    std::unique_lock<std::shared_mutex> lock(g_registry_mutex);
                    g_saved_patches.erase(target_addr);
                    LOGW("[PATCH] Failed %s (rc=%d)", label.c_str(), rc);
                }
            } else {
                if (!is_range_executable(mod, target_addr, 4)) {
                    LOGW("Instrument target out of executable segment bounds for %s @ %s+0x%llx",
                         label.c_str(), module_name.c_str(),
                         static_cast<unsigned long long>(entry->rva));
                    continue;
                }
                {
                    std::shared_lock<std::shared_mutex> lock(g_registry_mutex);
                    if (g_addr_to_slot.find(target_addr) != g_addr_to_slot.end()) {
                        LOGI("[INSTR] Skipping duplicate hook %s @ %s+0x%llx",
                             label.c_str(), module_name.c_str(),
                             static_cast<unsigned long long>(entry->rva));
                        continue;
                    }
                }
                auto slot = std::make_unique<TraceSlot>();
                slot->label = label;
                TraceSlot *raw_slot = slot.get();
                {
                    std::unique_lock<std::shared_mutex> lock(g_registry_mutex);
                    g_addr_to_slot[target_addr] = raw_slot;
                    g_trace_slots.push_back(std::move(slot));
                }

                int rc = DobbyInstrument(target, trace_pre_handler);
                if (rc == 0) {
                    ++applied;
                    LOGI("[INSTR] %s @ %s+0x%llx",
                         label.c_str(), module_name.c_str(),
                         static_cast<unsigned long long>(entry->rva));
                } else {
                    std::unique_lock<std::shared_mutex> lock(g_registry_mutex);
                    g_addr_to_slot.erase(target_addr);
                    LOGW("[INSTR] Failed %s (rc=%d)", label.c_str(), rc);
                }
            }
        }
    }
    return applied;
}

static void autoload_worker() {
    std::string proc = read_self_process_name();
    if (proc.empty()) return;
    size_t colon = proc.find(':');
    std::string pkg = (colon != std::string::npos) ? proc.substr(0, colon) : proc;
    std::string tag = stealth_tag_for_package(pkg);

    std::string candidates[2] = {
        "/data/user/0/" + pkg + "/cache/.rh_" + tag + ".json",
        "/data/data/" + pkg + "/cache/.rh_" + tag + ".json"
    };

    for (const auto &path : candidates) {
        std::string json = read_file_text(path.c_str());
        if (json.empty()) continue;

        std::string default_mod;
        std::vector<HookEntry> hooks;
        if (!parse_hook_profile(json, default_mod, hooks) || hooks.empty()) {
            LOGW("Failed to parse or empty profile: %s", path.c_str());
            continue;
        }
        int applied = apply_entries(hooks);
        LOGI("Zero-Frida Dobby RT applied %d/%zu hooks from %s", applied, hooks.size(), path.c_str());
        break;
    }
}

__attribute__((constructor))
static void on_runtime_loaded() {
    bool expected = false;
    if (g_autoload_started.compare_exchange_strong(expected, true)) {
        std::thread(autoload_worker).detach();
    }
}

} // namespace

extern "C" __attribute__((visibility("default")))
int reshift_apply_hook_profile_json(const char *json_text) {
    if (!json_text || json_text[0] == '\0') return -1;
    std::string default_mod;
    std::vector<HookEntry> hooks;
    if (!parse_hook_profile(std::string(json_text), default_mod, hooks)) return -1;
    return apply_entries(hooks);
}

extern "C" __attribute__((visibility("default")))
int reshift_apply_hook_profile(const char *json_path) {
    if (!json_path || json_path[0] == '\0') return -1;
    std::string json = read_file_text(json_path);
    if (json.empty()) return -1;
    return reshift_apply_hook_profile_json(json.c_str());
}

extern "C" __attribute__((visibility("default")))
int reshift_revert_all_hooks() {
    std::unique_lock<std::shared_mutex> lock(g_registry_mutex);
    int reverted = 0;

    for (auto &kv : g_saved_patches) {
        void *target = reinterpret_cast<void *>(kv.first);
        if (DobbyCodePatch(target, kv.second.data(), static_cast<uint32_t>(kv.second.size())) == 0) {
            ++reverted;
        }
    }
    g_saved_patches.clear();

    for (auto &kv : g_addr_to_slot) {
        void *target = reinterpret_cast<void *>(kv.first);
        if (DobbyDestroy(target) == 0) {
            ++reverted;
        }
    }
    g_addr_to_slot.clear();
    g_trace_slots.clear();
    return reverted;
}
