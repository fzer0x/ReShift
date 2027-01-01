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

static std::vector<TraceSlot *> g_trace_slots;
static std::unordered_map<uintptr_t, TraceSlot *> g_addr_to_slot;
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

struct ModuleLookupCtx {
    const char *name;
    uintptr_t base;
};

static int find_module_cb(struct dl_phdr_info *info, size_t, void *data) {
    auto *ctx = static_cast<ModuleLookupCtx *>(data);
    if (!ctx || !ctx->name || !info || !info->dlpi_name) return 0;
    if (std::strstr(info->dlpi_name, ctx->name) != nullptr) {
        ctx->base = static_cast<uintptr_t>(info->dlpi_addr);
        return 1;
    }
    return 0;
}

static uintptr_t wait_for_module_base(const std::string &module_name, int timeout_ms = 30000) {
    int elapsed = 0;
    while (elapsed <= timeout_ms) {
        ModuleLookupCtx ctx{module_name.c_str(), 0};
        dl_iterate_phdr(find_module_cb, &ctx);
        if (ctx.base != 0) return ctx.base;
        usleep(250 * 1000);
        elapsed += 250;
    }
    return 0;
}

static void trace_pre_handler(void *address, DobbyRegisterContext * /* ctx */) {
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
    int applied = 0;
    for (const auto &entry : hooks) {
        uintptr_t base = wait_for_module_base(entry.module_name, 30000);
        if (base == 0) {
            LOGW("Module %s not loaded in time for %s::%s",
                 entry.module_name.c_str(), entry.class_name.c_str(), entry.method_name.c_str());
            continue;
        }

        if (entry.near_branch) {
            dobby_enable_near_branch_trampoline();
        }

        void *target = reinterpret_cast<void *>(base + static_cast<uintptr_t>(entry.rva));
        std::string label = entry.class_name + "::" + entry.method_name;

        if (entry.action == "code_patch" && !entry.patch_bytes_hex.empty()) {
            std::vector<uint8_t> patch;
            if (!hex_to_bytes(entry.patch_bytes_hex, patch)) {
                LOGW("Invalid patchBytesHex for %s", label.c_str());
                continue;
            }
            int rc = DobbyCodePatch(target, patch.data(), static_cast<uint32_t>(patch.size()));
            if (rc == 0) {
                ++applied;
                LOGI("[PATCH] %s @ %s+0x%llx (%zu bytes, %s)",
                     label.c_str(), entry.module_name.c_str(),
                     static_cast<unsigned long long>(entry.rva),
                     patch.size(), entry.preset.c_str());
            } else {
                LOGW("[PATCH] Failed %s (rc=%d)", label.c_str(), rc);
            }
        } else {
            auto *slot = new TraceSlot{label, {0}};
            g_trace_slots.push_back(slot);
            g_addr_to_slot[reinterpret_cast<uintptr_t>(target)] = slot;

            int rc = DobbyInstrument(target, trace_pre_handler);
            if (rc == 0) {
                ++applied;
                LOGI("[INSTR] %s @ %s+0x%llx",
                     label.c_str(), entry.module_name.c_str(),
                     static_cast<unsigned long long>(entry.rva));
            } else {
                LOGW("[INSTR] Failed %s (rc=%d)", label.c_str(), rc);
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
