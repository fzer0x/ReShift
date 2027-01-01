#include <jni.h>
#include <string>
#include <optional>
#include <mutex>
#include <atomic>
#include <vector>
#include <unordered_map>
#include <cstring>
#include <cstdio>
#include <cstdint>
#include <cstdarg>
#include <cerrno>
#include <algorithm>
#include <cctype>
#include <fcntl.h>
#include <unistd.h>
#include <sys/stat.h>
#include <sys/vfs.h>
#include <sys/syscall.h>
#include <sys/utsname.h>
#include <sys/system_properties.h>
#include <dlfcn.h>
#include <link.h>
#include <android/log.h>
#include <bytehook.h>
#include <dobby.h>

#ifndef MFD_CLOEXEC
#define MFD_CLOEXEC 0x0001U
#endif

#ifndef O_TMPFILE
#define O_TMPFILE 020000000
#endif

#ifndef PROC_SUPER_MAGIC
#define PROC_SUPER_MAGIC 0x9fa0
#endif

#define LOG_TAG "ReShiftNativeSpoofer"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

// OpenGL / EGL / Vulkan ABI constants (no GLES/EGL/Vulkan link dependency required)
constexpr uint32_t kGlVendor = 0x1F00;
constexpr uint32_t kGlRenderer = 0x1F01;
constexpr int32_t kEglVendor = 0x3053;
constexpr size_t kVkVendorIdOffset = 8;
constexpr size_t kVkDeviceNameOffset = 20;
constexpr size_t kVkMaxPhysicalDeviceNameSize = 256;

struct SpoofConfig {
    std::string brand;
    std::string manufacturer;
    std::string model;
    std::string product;
    std::string device;
    std::string board;
    std::string hardware;
    std::string fingerprint;
    std::string serial;
    std::string releaseVersion;
    std::string sdkInt;
    std::string securityPatch;
    std::string glVendor;
    std::string glRenderer;
};

static SpoofConfig g_config;
static std::mutex g_config_mutex;
static std::mutex g_hook_mutex;
static bool g_hooks_installed = false;

// Lock-free fast-path flags
static std::atomic<bool> g_active{false};
static std::atomic<bool> g_spoof_gpu{true};
static std::atomic<bool> g_hide_proc_and_root{true};
static std::atomic<bool> g_spoof_verified_boot{true};

// Pointer-stable C-string buffers for glGetString / eglQueryString
static char g_gl_vendor_buf[256] = {0};
static char g_gl_renderer_buf[256] = {0};
static uint32_t g_vk_vendor_id = 0;

// Track virtualized memfd -> original /proc path to hide memfd artifacts from readlink(/proc/self/fd/<N>)
static std::mutex g_virtual_fd_mutex;
static std::unordered_map<int, std::string> g_virtual_proc_fds;

static std::atomic<uint32_t> g_memfd_seq{0};

static void register_virtual_proc_fd(int fd, const std::string &original_path) {
    if (fd < 0) return;
    std::lock_guard<std::mutex> lock(g_virtual_fd_mutex);
    g_virtual_proc_fds[fd] = original_path;
}

static void unregister_virtual_proc_fd(int fd) {
    if (fd < 0) return;
    std::lock_guard<std::mutex> lock(g_virtual_fd_mutex);
    g_virtual_proc_fds.erase(fd);
}

static bool is_virtual_proc_fd(int fd) {
    if (fd < 0) return false;
    std::lock_guard<std::mutex> lock(g_virtual_fd_mutex);
    return g_virtual_proc_fds.find(fd) != g_virtual_proc_fds.end();
}

static void clone_virtual_proc_fd(int oldfd, int newfd) {
    if (newfd < 0) return;
    std::lock_guard<std::mutex> lock(g_virtual_fd_mutex);
    auto it = g_virtual_proc_fds.find(oldfd);
    if (it != g_virtual_proc_fds.end()) {
        g_virtual_proc_fds[newfd] = it->second;
    } else if (newfd != oldfd) {
        g_virtual_proc_fds.erase(newfd);
    }
}

static std::optional<std::string> lookup_virtual_proc_fd_for_link(const char *path) {
    if (!path || strncmp(path, "/proc/", 6) != 0) return std::nullopt;
    const char *rest = path + 6;
    if (strncmp(rest, "self/fd/", 8) == 0) {
        rest += 8;
    } else if (rest[0] >= '0' && rest[0] <= '9') {
        while (*rest >= '0' && *rest <= '9') ++rest;
        if (strncmp(rest, "/fd/", 4) != 0) return std::nullopt;
        rest += 4;
    } else {
        return std::nullopt;
    }
    if (*rest < '0' || *rest > '9') return std::nullopt;
    char *endptr = nullptr;
    long fd_val = strtol(rest, &endptr, 10);
    if (endptr == rest || *endptr != '\0' || fd_val < 0 || fd_val > INT32_MAX) return std::nullopt;

    std::lock_guard<std::mutex> lock(g_virtual_fd_mutex);
    auto it = g_virtual_proc_fds.find(static_cast<int>(fd_val));
    if (it != g_virtual_proc_fds.end()) {
        return it->second;
    }
    return std::nullopt;
}

static std::string resolve_at_path(int dirfd, const char *pathname) {
    if (!pathname) return "";
    if (pathname[0] == '/' || dirfd == AT_FDCWD) {
        return std::string(pathname);
    }
    char link_path[64];
    snprintf(link_path, sizeof(link_path), "/proc/self/fd/%d", dirfd);
    char base_buf[512];
    ssize_t n = static_cast<ssize_t>(syscall(__NR_readlinkat, AT_FDCWD, link_path, base_buf, sizeof(base_buf) - 1));
    if (n <= 0) {
        return std::string(pathname);
    }
    base_buf[n] = '\0';
    std::string full(base_buf);
    if (!full.empty() && full.back() != '/') {
        full.push_back('/');
    }
    full.append(pathname);
    return full;
}

static std::string to_lower(const std::string &str) {
    std::string lower = str;
    std::transform(lower.begin(), lower.end(), lower.begin(),
                   [](unsigned char c) { return static_cast<char>(std::tolower(c)); });
    return lower;
}

static bool ends_with(const std::string &str, const std::string &suffix) {
    return str.size() >= suffix.size() &&
           str.compare(str.size() - suffix.size(), suffix.size(), suffix) == 0;
}

static bool starts_with(const char *str, const char *prefix) {
    return str != nullptr && strncmp(str, prefix, strlen(prefix)) == 0;
}

static uint32_t infer_vulkan_vendor_id(const std::string &vendor, const std::string &renderer) {
    std::string combined = to_lower(vendor + " " + renderer);
    if (combined.find("qualcomm") != std::string::npos || combined.find("adreno") != std::string::npos) {
        return 0x5143; // Qualcomm
    }
    if (combined.find("arm") != std::string::npos || combined.find("mali") != std::string::npos ||
        combined.find("immortalis") != std::string::npos) {
        return 0x13B5; // ARM
    }
    if (combined.find("imagination") != std::string::npos || combined.find("powervr") != std::string::npos) {
        return 0x1010; // Imagination Technologies
    }
    if (combined.find("samsung") != std::string::npos || combined.find("xclipse") != std::string::npos) {
        return 0x144D; // Samsung
    }
    if (combined.find("nvidia") != std::string::npos || combined.find("tegra") != std::string::npos) {
        return 0x10DE; // NVIDIA
    }
    return 0;
}

// ============================================================================
// 1. System Property Spoofing (Hardware + Verified Boot / Security Props)
// ============================================================================

static std::optional<std::string> get_spoofed_value(const char *name) {
    if (!name || name[0] == '\0' || !g_active.load(std::memory_order_acquire)) {
        return std::nullopt;
    }

    std::lock_guard<std::mutex> lock(g_config_mutex);
    std::string k = to_lower(name);

    // Security / Verified Boot / Debuggable properties
    if (g_spoof_verified_boot.load(std::memory_order_relaxed)) {
        if (k == "ro.boot.verifiedbootstate") return std::string("green");
        if (k == "ro.boot.flash.locked") return std::string("1");
        if (k == "ro.boot.vbmeta.device_state") return std::string("locked");
        if (k == "ro.boot.veritymode") return std::string("enforcing");
        if (k == "ro.boot.warranty_bit" || k == "ro.warranty_bit") return std::string("0");
        if (k == "ro.debuggable" || k == "ro.boot.qemu") return std::string("0");
        if (k == "ro.secure") return std::string("1");
        if (k == "sys.oem_unlock_allowed") return std::string("0");
        if (k == "ro.build.tags" || ends_with(k, ".build.tags")) return std::string("release-keys");
        if (k == "ro.build.type" || ends_with(k, ".build.type")) return std::string("user");
    }

    std::string hwLower = to_lower(g_config.hardware);
    std::string boardLower = to_lower(g_config.board);
    bool isQcom = hwLower.find("qcom") != std::string::npos ||
                  boardLower.find("kalama") != std::string::npos ||
                  boardLower.find("pineapple") != std::string::npos ||
                  boardLower.find("shennong") != std::string::npos;

    if (ends_with(k, ".model") || k == "ro.product.model" || k == "ro.product.marketname") {
        return g_config.model;
    }
    if (ends_with(k, ".brand") || k == "ro.product.brand") {
        return g_config.brand;
    }
    if (ends_with(k, ".manufacturer") || k == "ro.product.manufacturer") {
        return g_config.manufacturer;
    }
    if (ends_with(k, ".device") || k == "ro.product.device") {
        return g_config.device;
    }
    if ((ends_with(k, ".name") && k.find("ro.product") == 0) || k == "ro.product.name") {
        return g_config.product;
    }
    if (k == "ro.product.board" || k == "ro.board.platform" || k == "ro.mediatek.platform") {
        return g_config.board;
    }
    if (k == "ro.hardware" || k == "ro.boot.hardware" || k == "ro.chipname") {
        return g_config.hardware;
    }
    if (ends_with(k, ".fingerprint") || k == "ro.build.fingerprint") {
        return g_config.fingerprint;
    }
    if (k == "ro.serialno" || k == "ro.boot.serialno") {
        return g_config.serial;
    }
    if (ends_with(k, ".version.release") || k == "ro.build.version.release") {
        return g_config.releaseVersion;
    }
    if (ends_with(k, ".version.sdk") || k == "ro.build.version.sdk") {
        return g_config.sdkInt;
    }
    if (ends_with(k, ".version.security_patch") || k == "ro.build.version.security_patch") {
        return g_config.securityPatch;
    }
    if (k == "ro.soc.manufacturer") {
        return isQcom ? std::string("Qualcomm") : g_config.manufacturer;
    }
    if (k == "ro.soc.model") {
        return g_config.board;
    }

    return std::nullopt;
}

static int hooked_system_property_get(const char *name, char *value) {
    BYTEHOOK_STACK_SCOPE();

    auto spoofed = get_spoofed_value(name);
    if (spoofed.has_value() && !spoofed->empty() && value != nullptr) {
        size_t copyLen = std::min(spoofed->size(), static_cast<size_t>(PROP_VALUE_MAX - 1));
        std::memcpy(value, spoofed->data(), copyLen);
        value[copyLen] = '\0';
        return static_cast<int>(copyLen);
    }

    return BYTEHOOK_CALL_PREV(hooked_system_property_get, name, value);
}

static int hooked_system_property_read(const prop_info *pi, char *name, char *value) {
    BYTEHOOK_STACK_SCOPE();

    char local_name[PROP_NAME_MAX] = {0};
    char *name_target = name != nullptr ? name : local_name;
    int ret = BYTEHOOK_CALL_PREV(hooked_system_property_read, pi, name_target, value);
    if (ret >= 0 && name_target[0] != '\0' && value != nullptr) {
        auto spoofed = get_spoofed_value(name_target);
        if (spoofed.has_value() && !spoofed->empty()) {
            size_t copyLen = std::min(spoofed->size(), static_cast<size_t>(PROP_VALUE_MAX - 1));
            std::memcpy(value, spoofed->data(), copyLen);
            value[copyLen] = '\0';
            return static_cast<int>(copyLen);
        }
    }
    return ret;
}

struct CallbackWrapper {
    void (*orig_cb)(void *cookie, const char *name, const char *value, uint32_t serial);
    void *orig_cookie;
};

static void intercept_prop_cb(void *cookie, const char *name, const char *value, uint32_t serial) {
    auto *wrapper = static_cast<CallbackWrapper *>(cookie);
    if (!wrapper || !wrapper->orig_cb) return;

    auto spoofed = get_spoofed_value(name);
    if (spoofed.has_value() && !spoofed->empty()) {
        wrapper->orig_cb(wrapper->orig_cookie, name, spoofed->c_str(), serial);
    } else {
        wrapper->orig_cb(wrapper->orig_cookie, name, value, serial);
    }
}

static void hooked_system_property_read_callback(
        const prop_info *pi,
        void (*callback)(void *cookie, const char *name, const char *value, uint32_t serial),
        void *cookie) {
    BYTEHOOK_STACK_SCOPE();

    if (callback != nullptr) {
        CallbackWrapper wrapper{callback, cookie};
        BYTEHOOK_CALL_PREV(
                hooked_system_property_read_callback,
                pi,
                intercept_prop_cb,
                &wrapper
        );
    } else {
        BYTEHOOK_CALL_PREV(
                hooked_system_property_read_callback,
                pi,
                callback,
                cookie
        );
    }
}

// ============================================================================
// 2. Native GPU Spoofing (OpenGL ES, EGL, Vulkan)
// ============================================================================

static const unsigned char *hooked_glGetString(uint32_t name) {
    BYTEHOOK_STACK_SCOPE();

    if (g_active.load(std::memory_order_acquire) && g_spoof_gpu.load(std::memory_order_relaxed)) {
        if (name == kGlVendor && g_gl_vendor_buf[0] != '\0') {
            return reinterpret_cast<const unsigned char *>(g_gl_vendor_buf);
        }
        if (name == kGlRenderer && g_gl_renderer_buf[0] != '\0') {
            return reinterpret_cast<const unsigned char *>(g_gl_renderer_buf);
        }
    }

    return BYTEHOOK_CALL_PREV(hooked_glGetString, name);
}

static const char *hooked_eglQueryString(void *dpy, int32_t name) {
    BYTEHOOK_STACK_SCOPE();

    if (g_active.load(std::memory_order_acquire) && g_spoof_gpu.load(std::memory_order_relaxed)) {
        if (name == kEglVendor && g_gl_vendor_buf[0] != '\0') {
            return g_gl_vendor_buf;
        }
    }

    return BYTEHOOK_CALL_PREV(hooked_eglQueryString, dpy, name);
}

static void hooked_vkGetPhysicalDeviceProperties(void *physicalDevice, void *pProperties) {
    BYTEHOOK_STACK_SCOPE();

    BYTEHOOK_CALL_PREV(hooked_vkGetPhysicalDeviceProperties, physicalDevice, pProperties);

    if (pProperties != nullptr &&
        g_active.load(std::memory_order_acquire) &&
        g_spoof_gpu.load(std::memory_order_relaxed)) {
        auto *base = static_cast<uint8_t *>(pProperties);
        if (g_vk_vendor_id != 0) {
            std::memcpy(base + kVkVendorIdOffset, &g_vk_vendor_id, sizeof(uint32_t));
        }
        if (g_gl_renderer_buf[0] != '\0') {
            char *deviceName = reinterpret_cast<char *>(base + kVkDeviceNameOffset);
            std::memset(deviceName, 0, kVkMaxPhysicalDeviceNameSize);
            std::strncpy(deviceName, g_gl_renderer_buf, kVkMaxPhysicalDeviceNameSize - 1);
        }
    }
}

// ============================================================================
// 3. /proc Filtering & Root/Tool Path Hiding via raw syscalls + memfd_create
// ============================================================================

enum class ProcFilterKind {
    NONE,
    MAPS_OR_MOUNTS,
    STATUS,
    CPUINFO
};

static bool is_hidden_root_or_tool_path(const char *path) {
    if (!path || path[0] != '/') return false;

    static const char *const kBlockedExactOrPrefix[] = {
            "/sbin/su",
            "/system/bin/su",
            "/system/xbin/su",
            "/vendor/bin/su",
            "/su/bin/su",
            "/system/app/Superuser.apk",
            "/data/adb/magisk",
            "/data/adb/ksu",
            "/data/adb/ap",
            "/data/adb/reshift",
            "/data/adb/modules/snakeloader_frida",
            "/data/local/tmp/frida",
            "/data/local/tmp/re.frida.server",
            "/dev/magisk",
            "/cache/magisk.log"
    };

    for (const char *blocked : kBlockedExactOrPrefix) {
        if (starts_with(path, blocked)) {
            return true;
        }
    }
    return false;
}

static ProcFilterKind classify_proc_path(const char *path) {
    if (!path || !starts_with(path, "/proc/")) return ProcFilterKind::NONE;

    if (strcmp(path, "/proc/cpuinfo") == 0) {
        return ProcFilterKind::CPUINFO;
    }

    // Match /proc/self/... or /proc/<pid>/...
    const char *rest = path + 6;
    if (starts_with(rest, "self/")) {
        rest += 5;
    } else if (rest[0] >= '0' && rest[0] <= '9') {
        while (*rest >= '0' && *rest <= '9') ++rest;
        if (*rest != '/') return ProcFilterKind::NONE;
        ++rest;
    } else {
        return ProcFilterKind::NONE;
    }

    if (strcmp(rest, "maps") == 0 || strcmp(rest, "smaps") == 0 ||
        strcmp(rest, "mountinfo") == 0 || strcmp(rest, "mounts") == 0) {
        return ProcFilterKind::MAPS_OR_MOUNTS;
    }
    if (strcmp(rest, "status") == 0) {
        return ProcFilterKind::STATUS;
    }
    return ProcFilterKind::NONE;
}

static bool contains_suspicious_maps_token(const std::string &line) {
    std::string lower = to_lower(line);
    static const char *const kTokens[] = {
            "frida",
            "re_gadget",
            "libsc_",
            "gum-js-loop",
            "lsposed",
            "edxposed",
            "xposed",
            "zygisk",
            "magisk",
            "reshift",
            "snakeloader",
            "bytehook",
            "/data/adb/"
    };
    for (const char *tok : kTokens) {
        if (lower.find(tok) != std::string::npos) {
            return true;
        }
    }
    return false;
}

static std::string filter_proc_content(const std::string &raw, ProcFilterKind kind) {
    std::string out;
    out.reserve(raw.size());

    std::string spoofedHw;
    if (kind == ProcFilterKind::CPUINFO) {
        std::lock_guard<std::mutex> lock(g_config_mutex);
        spoofedHw = !g_config.hardware.empty() ? g_config.hardware : g_config.board;
    }

    size_t start = 0;
    while (start < raw.size()) {
        size_t nl = raw.find('\n', start);
        size_t end = (nl == std::string::npos) ? raw.size() : (nl + 1);
        std::string line = raw.substr(start, end - start);
        start = end;

        if (kind == ProcFilterKind::MAPS_OR_MOUNTS) {
            if (contains_suspicious_maps_token(line)) {
                continue;
            }
            out.append(line);
        } else if (kind == ProcFilterKind::STATUS) {
            if (line.rfind("TracerPid:", 0) == 0) {
                out.append("TracerPid:\t0\n");
            } else {
                out.append(line);
            }
        } else if (kind == ProcFilterKind::CPUINFO) {
            if (!spoofedHw.empty() && line.rfind("Hardware", 0) == 0 && line.find(':') != std::string::npos) {
                out.append("Hardware\t: ");
                out.append(spoofedHw);
                out.push_back('\n');
            } else {
                out.append(line);
            }
        }
    }
    return out;
}

static int create_filtered_proc_fd(const char *path, ProcFilterKind kind) {
    int real_fd = static_cast<int>(syscall(__NR_openat, AT_FDCWD, path, O_RDONLY | O_CLOEXEC, 0));
    if (real_fd < 0) return -1;

    std::string raw;
    char buf[4096];
    ssize_t n;
    while ((n = read(real_fd, buf, sizeof(buf))) > 0) {
        raw.append(buf, static_cast<size_t>(n));
        // Guard against pathological reads
        if (raw.size() > 8 * 1024 * 1024) break;
    }
    close(real_fd);

    std::string filtered = filter_proc_content(raw, kind);

    char memfd_name[32];
    uint32_t seq = g_memfd_seq.fetch_add(1, std::memory_order_relaxed);
    snprintf(memfd_name, sizeof(memfd_name), "ashmem-%x", (static_cast<unsigned int>(getpid()) ^ (seq * 2654435761u)) & 0xFFFFu);
    int mem_fd = static_cast<int>(syscall(__NR_memfd_create, memfd_name, MFD_CLOEXEC));
    if (mem_fd < 0) return -1;

    size_t written = 0;
    while (written < filtered.size()) {
        ssize_t w = write(mem_fd, filtered.data() + written, filtered.size() - written);
        if (w <= 0) {
            if (w < 0 && errno == EINTR) continue;
            close(mem_fd);
            return -1;
        }
        written += static_cast<size_t>(w);
    }
    lseek(mem_fd, 0, SEEK_SET);
    register_virtual_proc_fd(mem_fd, path);
    return mem_fd;
}

static int hooked_openat(int dirfd, const char *pathname, int flags, ...) {
    BYTEHOOK_STACK_SCOPE();

    mode_t mode = 0;
    if ((flags & O_CREAT) != 0 || (flags & O_TMPFILE) == O_TMPFILE) {
        va_list ap;
        va_start(ap, flags);
        mode = static_cast<mode_t>(va_arg(ap, int));
        va_end(ap);
    }

    if (pathname != nullptr &&
        g_active.load(std::memory_order_acquire) &&
        g_hide_proc_and_root.load(std::memory_order_relaxed)) {
        std::string resolved = resolve_at_path(dirfd, pathname);
        if (is_hidden_root_or_tool_path(resolved.c_str())) {
            errno = ENOENT;
            return -1;
        }
        if ((flags & O_ACCMODE) == O_RDONLY) {
            ProcFilterKind kind = classify_proc_path(resolved.c_str());
            if (kind != ProcFilterKind::NONE) {
                int filtered_fd = create_filtered_proc_fd(resolved.c_str(), kind);
                if (filtered_fd >= 0) {
                    return filtered_fd;
                }
            }
        }
    }

    return BYTEHOOK_CALL_PREV(hooked_openat, dirfd, pathname, flags, mode);
}

static int hooked_open(const char *pathname, int flags, ...) {
    BYTEHOOK_STACK_SCOPE();

    mode_t mode = 0;
    if ((flags & O_CREAT) != 0 || (flags & O_TMPFILE) == O_TMPFILE) {
        va_list ap;
        va_start(ap, flags);
        mode = static_cast<mode_t>(va_arg(ap, int));
        va_end(ap);
    }

    if (pathname != nullptr &&
        g_active.load(std::memory_order_acquire) &&
        g_hide_proc_and_root.load(std::memory_order_relaxed)) {
        if (is_hidden_root_or_tool_path(pathname)) {
            errno = ENOENT;
            return -1;
        }
        if ((flags & O_ACCMODE) == O_RDONLY) {
            ProcFilterKind kind = classify_proc_path(pathname);
            if (kind != ProcFilterKind::NONE) {
                int filtered_fd = create_filtered_proc_fd(pathname, kind);
                if (filtered_fd >= 0) {
                    return filtered_fd;
                }
            }
        }
    }

    return BYTEHOOK_CALL_PREV(hooked_open, pathname, flags, mode);
}

static FILE *hooked_fopen(const char *pathname, const char *mode) {
    BYTEHOOK_STACK_SCOPE();

    if (pathname != nullptr &&
        g_active.load(std::memory_order_acquire) &&
        g_hide_proc_and_root.load(std::memory_order_relaxed)) {
        if (is_hidden_root_or_tool_path(pathname)) {
            errno = ENOENT;
            return nullptr;
        }
        if (mode != nullptr && mode[0] == 'r') {
            ProcFilterKind kind = classify_proc_path(pathname);
            if (kind != ProcFilterKind::NONE) {
                int filtered_fd = create_filtered_proc_fd(pathname, kind);
                if (filtered_fd >= 0) {
                    FILE *fp = fdopen(filtered_fd, mode);
                    if (fp != nullptr) {
                        return fp;
                    }
                    close(filtered_fd);
                }
            }
        }
    }

    return BYTEHOOK_CALL_PREV(hooked_fopen, pathname, mode);
}

static int hooked_access(const char *pathname, int mode) {
    BYTEHOOK_STACK_SCOPE();

    if (pathname != nullptr &&
        g_active.load(std::memory_order_acquire) &&
        g_hide_proc_and_root.load(std::memory_order_relaxed) &&
        is_hidden_root_or_tool_path(pathname)) {
        errno = ENOENT;
        return -1;
    }

    return BYTEHOOK_CALL_PREV(hooked_access, pathname, mode);
}

static int hooked_faccessat(int dirfd, const char *pathname, int mode, int flags) {
    BYTEHOOK_STACK_SCOPE();

    if (pathname != nullptr &&
        g_active.load(std::memory_order_acquire) &&
        g_hide_proc_and_root.load(std::memory_order_relaxed)) {
        std::string resolved = resolve_at_path(dirfd, pathname);
        if (is_hidden_root_or_tool_path(resolved.c_str())) {
            errno = ENOENT;
            return -1;
        }
    }

    return BYTEHOOK_CALL_PREV(hooked_faccessat, dirfd, pathname, mode, flags);
}

static int hooked_stat(const char *pathname, struct stat *statbuf) {
    BYTEHOOK_STACK_SCOPE();

    if (pathname != nullptr &&
        g_active.load(std::memory_order_acquire) &&
        g_hide_proc_and_root.load(std::memory_order_relaxed) &&
        is_hidden_root_or_tool_path(pathname)) {
        errno = ENOENT;
        return -1;
    }

    return BYTEHOOK_CALL_PREV(hooked_stat, pathname, statbuf);
}

static int hooked_lstat(const char *pathname, struct stat *statbuf) {
    BYTEHOOK_STACK_SCOPE();

    if (pathname != nullptr &&
        g_active.load(std::memory_order_acquire) &&
        g_hide_proc_and_root.load(std::memory_order_relaxed) &&
        is_hidden_root_or_tool_path(pathname)) {
        errno = ENOENT;
        return -1;
    }

    return BYTEHOOK_CALL_PREV(hooked_lstat, pathname, statbuf);
}

static int hooked_fstatat(int dirfd, const char *pathname, struct stat *statbuf, int flags) {
    BYTEHOOK_STACK_SCOPE();

    if (pathname != nullptr &&
        g_active.load(std::memory_order_acquire) &&
        g_hide_proc_and_root.load(std::memory_order_relaxed)) {
        std::string resolved = resolve_at_path(dirfd, pathname);
        if (is_hidden_root_or_tool_path(resolved.c_str())) {
            errno = ENOENT;
            return -1;
        }
    }

    return BYTEHOOK_CALL_PREV(hooked_fstatat, dirfd, pathname, statbuf, flags);
}

static ssize_t hooked_readlink(const char *pathname, char *buf, size_t bufsiz) {
    BYTEHOOK_STACK_SCOPE();

    if (pathname != nullptr && buf != nullptr && bufsiz > 0 &&
        g_active.load(std::memory_order_acquire) &&
        g_hide_proc_and_root.load(std::memory_order_relaxed)) {
        if (is_hidden_root_or_tool_path(pathname)) {
            errno = ENOENT;
            return -1;
        }
        auto fake_target = lookup_virtual_proc_fd_for_link(pathname);
        if (fake_target.has_value()) {
            size_t copyLen = std::min(fake_target->size(), bufsiz);
            std::memcpy(buf, fake_target->data(), copyLen);
            return static_cast<ssize_t>(copyLen);
        }
    }

    return BYTEHOOK_CALL_PREV(hooked_readlink, pathname, buf, bufsiz);
}

static ssize_t hooked_readlinkat(int dirfd, const char *pathname, char *buf, size_t bufsiz) {
    BYTEHOOK_STACK_SCOPE();

    if (pathname != nullptr && buf != nullptr && bufsiz > 0 &&
        g_active.load(std::memory_order_acquire) &&
        g_hide_proc_and_root.load(std::memory_order_relaxed)) {
        std::string resolved = resolve_at_path(dirfd, pathname);
        if (is_hidden_root_or_tool_path(resolved.c_str())) {
            errno = ENOENT;
            return -1;
        }
        auto fake_target = lookup_virtual_proc_fd_for_link(resolved.c_str());
        if (fake_target.has_value()) {
            size_t copyLen = std::min(fake_target->size(), bufsiz);
            std::memcpy(buf, fake_target->data(), copyLen);
            return static_cast<ssize_t>(copyLen);
        }
    }

    return BYTEHOOK_CALL_PREV(hooked_readlinkat, dirfd, pathname, buf, bufsiz);
}

static int hooked_close(int fd) {
    BYTEHOOK_STACK_SCOPE();
    unregister_virtual_proc_fd(fd);
    return BYTEHOOK_CALL_PREV(hooked_close, fd);
}

static int hooked_dup(int oldfd) {
    BYTEHOOK_STACK_SCOPE();
    int newfd = BYTEHOOK_CALL_PREV(hooked_dup, oldfd);
    if (newfd >= 0 && g_active.load(std::memory_order_acquire)) {
        clone_virtual_proc_fd(oldfd, newfd);
    }
    return newfd;
}

static int hooked_dup2(int oldfd, int newfd) {
    BYTEHOOK_STACK_SCOPE();
    int ret = BYTEHOOK_CALL_PREV(hooked_dup2, oldfd, newfd);
    if (ret >= 0 && g_active.load(std::memory_order_acquire)) {
        clone_virtual_proc_fd(oldfd, ret);
    }
    return ret;
}

static int hooked_dup3(int oldfd, int newfd, int flags) {
    BYTEHOOK_STACK_SCOPE();
    int ret = BYTEHOOK_CALL_PREV(hooked_dup3, oldfd, newfd, flags);
    if (ret >= 0 && g_active.load(std::memory_order_acquire)) {
        clone_virtual_proc_fd(oldfd, ret);
    }
    return ret;
}

static int hooked_fcntl(int fd, int cmd, ...) {
    BYTEHOOK_STACK_SCOPE();
    va_list ap;
    va_start(ap, cmd);
    long arg = va_arg(ap, long);
    va_end(ap);

    int ret = BYTEHOOK_CALL_PREV(hooked_fcntl, fd, cmd, arg);
    if (ret >= 0 && g_active.load(std::memory_order_acquire) &&
        (cmd == F_DUPFD || cmd == F_DUPFD_CLOEXEC)) {
        clone_virtual_proc_fd(fd, ret);
    }
    return ret;
}

static int hooked_fstat(int fd, struct stat *statbuf) {
    BYTEHOOK_STACK_SCOPE();
    int ret = BYTEHOOK_CALL_PREV(hooked_fstat, fd, statbuf);
    if (ret == 0 && statbuf != nullptr &&
        g_active.load(std::memory_order_acquire) &&
        g_hide_proc_and_root.load(std::memory_order_relaxed) &&
        is_virtual_proc_fd(fd)) {
        // Real procfs pseudo-files (/proc/self/maps, status, cpuinfo) report st_size == 0
        statbuf->st_size = 0;
        statbuf->st_blocks = 0;
    }
    return ret;
}

static int hooked_fstatfs(int fd, struct statfs *buf) {
    BYTEHOOK_STACK_SCOPE();
    int ret = BYTEHOOK_CALL_PREV(hooked_fstatfs, fd, buf);
    if (ret == 0 && buf != nullptr &&
        g_active.load(std::memory_order_acquire) &&
        g_hide_proc_and_root.load(std::memory_order_relaxed) &&
        is_virtual_proc_fd(fd)) {
        // Mask TMPFS_MAGIC of memfd as PROC_SUPER_MAGIC
        buf->f_type = PROC_SUPER_MAGIC;
    }
    return ret;
}

// ============================================================================
// 4. uname() Kernel String Sanitization
// ============================================================================

static void sanitize_kernel_string(char *field, size_t max_len) {
    if (!field || field[0] == '\0') return;
    std::string s(field);
    static const char *const kStripTokens[] = {
            "-KernelSU", "-kernelsu", "-KSU", "-ksu",
            "-Magisk", "-magisk", "-LineageOS", "-lineage",
            "-nethunter", "-dirty"
    };
    bool modified = false;
    for (const char *tok : kStripTokens) {
        size_t pos;
        while ((pos = s.find(tok)) != std::string::npos) {
            s.erase(pos, strlen(tok));
            modified = true;
        }
    }
    if (modified) {
        std::strncpy(field, s.c_str(), max_len - 1);
        field[max_len - 1] = '\0';
    }
}

static int hooked_uname(struct utsname *buf) {
    BYTEHOOK_STACK_SCOPE();

    int ret = BYTEHOOK_CALL_PREV(hooked_uname, buf);
    if (ret == 0 && buf != nullptr &&
        g_active.load(std::memory_order_acquire) &&
        g_hide_proc_and_root.load(std::memory_order_relaxed)) {
        sanitize_kernel_string(buf->release, sizeof(buf->release));
        sanitize_kernel_string(buf->version, sizeof(buf->version));
    }
    return ret;
}

// ============================================================================
// Hook Registration (Hybrid: Dobby Inline Hooks + ByteHook PLT/GOT)
// ============================================================================

struct ModuleLookupCtx {
    const char *target_name;
    uintptr_t base;
};

static int dl_phdr_find_module_cb(struct dl_phdr_info *info, size_t /* size */, void *data) {
    auto *ctx = static_cast<ModuleLookupCtx *>(data);
    if (!ctx || !ctx->target_name || !info || !info->dlpi_name) return 0;
    if (std::strstr(info->dlpi_name, ctx->target_name) != nullptr) {
        ctx->base = static_cast<uintptr_t>(info->dlpi_addr);
        return 1;
    }
    return 0;
}

static uintptr_t find_module_base(const char *module_name) {
    if (!module_name || module_name[0] == '\0') return 0;
    ModuleLookupCtx ctx{module_name, 0};
    dl_iterate_phdr(dl_phdr_find_module_cb, &ctx);
    return ctx.base;
}

// Dobby trampoline originals for critical libc targets (avoids dlsym/internal PLT bypass)
static void (*g_dobby_orig_prop_read_cb)(
        const prop_info *pi,
        void (*callback)(void *cookie, const char *name, const char *value, uint32_t serial),
        void *cookie) = nullptr;
static int (*g_dobby_orig_openat)(int dirfd, const char *pathname, int flags, mode_t mode) = nullptr;
static ssize_t (*g_dobby_orig_readlinkat)(int dirfd, const char *pathname, char *buf, size_t bufsiz) = nullptr;
static int (*g_dobby_orig_fstat)(int fd, struct stat *statbuf) = nullptr;
static int (*g_dobby_orig_fstatfs)(int fd, struct statfs *buf) = nullptr;

static void dobby_hooked_prop_read_cb(
        const prop_info *pi,
        void (*callback)(void *cookie, const char *name, const char *value, uint32_t serial),
        void *cookie) {
    if (callback != nullptr) {
        CallbackWrapper wrapper{callback, cookie};
        g_dobby_orig_prop_read_cb(pi, intercept_prop_cb, &wrapper);
    } else {
        g_dobby_orig_prop_read_cb(pi, callback, cookie);
    }
}

static int dobby_hooked_openat(int dirfd, const char *pathname, int flags, ...) {
    mode_t mode = 0;
    if ((flags & O_CREAT) != 0 || (flags & O_TMPFILE) == O_TMPFILE) {
        va_list ap;
        va_start(ap, flags);
        mode = static_cast<mode_t>(va_arg(ap, int));
        va_end(ap);
    }

    if (pathname != nullptr &&
        g_active.load(std::memory_order_acquire) &&
        g_hide_proc_and_root.load(std::memory_order_relaxed)) {
        std::string resolved = resolve_at_path(dirfd, pathname);
        if (is_hidden_root_or_tool_path(resolved.c_str())) {
            errno = ENOENT;
            return -1;
        }
        if ((flags & O_ACCMODE) == O_RDONLY) {
            ProcFilterKind kind = classify_proc_path(resolved.c_str());
            if (kind != ProcFilterKind::NONE) {
                int filtered_fd = create_filtered_proc_fd(resolved.c_str(), kind);
                if (filtered_fd >= 0) {
                    return filtered_fd;
                }
            }
        }
    }

    return g_dobby_orig_openat(dirfd, pathname, flags, mode);
}

static ssize_t dobby_hooked_readlinkat(int dirfd, const char *pathname, char *buf, size_t bufsiz) {
    if (pathname != nullptr && buf != nullptr && bufsiz > 0 &&
        g_active.load(std::memory_order_acquire) &&
        g_hide_proc_and_root.load(std::memory_order_relaxed)) {
        std::string resolved = resolve_at_path(dirfd, pathname);
        if (is_hidden_root_or_tool_path(resolved.c_str())) {
            errno = ENOENT;
            return -1;
        }
        auto fake_target = lookup_virtual_proc_fd_for_link(resolved.c_str());
        if (fake_target.has_value()) {
            size_t copyLen = std::min(fake_target->size(), bufsiz);
            std::memcpy(buf, fake_target->data(), copyLen);
            return static_cast<ssize_t>(copyLen);
        }
    }

    return g_dobby_orig_readlinkat(dirfd, pathname, buf, bufsiz);
}

static int dobby_hooked_fstat(int fd, struct stat *statbuf) {
    int ret = g_dobby_orig_fstat(fd, statbuf);
    if (ret == 0 && statbuf != nullptr &&
        g_active.load(std::memory_order_acquire) &&
        g_hide_proc_and_root.load(std::memory_order_relaxed) &&
        is_virtual_proc_fd(fd)) {
        statbuf->st_size = 0;
        statbuf->st_blocks = 0;
    }
    return ret;
}

static int dobby_hooked_fstatfs(int fd, struct statfs *buf) {
    int ret = g_dobby_orig_fstatfs(fd, buf);
    if (ret == 0 && buf != nullptr &&
        g_active.load(std::memory_order_acquire) &&
        g_hide_proc_and_root.load(std::memory_order_relaxed) &&
        is_virtual_proc_fd(fd)) {
        buf->f_type = PROC_SUPER_MAGIC;
    }
    return ret;
}

static bool install_dobby_hook(const char *image_name, const char *symbol, void *fake_func, void **orig_func, int &installed_count) {
    void *target = DobbySymbolResolver(image_name, symbol);
    if (target == nullptr) {
        target = dlsym(RTLD_DEFAULT, symbol);
    }
    if (target == nullptr) {
        LOGW("DobbySymbolResolver failed for %s!%s", image_name ? image_name : "*", symbol);
        return false;
    }
    int status = DobbyHook(target, fake_func, orig_func);
    if (status == 0) {
        ++installed_count;
        return true;
    }
    LOGW("DobbyHook failed for %s (status=%d)", symbol, status);
    return false;
}

static void install_hook(const char *symbol, void *new_func, int &installed_count) {
    bytehook_stub_t stub = bytehook_hook_all(nullptr, symbol, new_func, nullptr, nullptr);
    if (stub != nullptr) {
        ++installed_count;
    } else {
        LOGW("Failed to install PLT hook for %s", symbol);
    }
}

static void install_native_hooks_once() {
    std::lock_guard<std::mutex> lock(g_hook_mutex);
    if (g_hooks_installed) return;

    // Enable compact ARM/ARM64 near-branch trampolines (fewer overwritten prologue bytes)
    dobby_enable_near_branch_trampoline();

    int initStatus = bytehook_init(BYTEHOOK_MODE_AUTOMATIC, false);
    if (initStatus != BYTEHOOK_STATUS_CODE_OK) {
        LOGE("bytehook_init failed with status: %d", initStatus);
        return;
    }

    // Never rewrite PLT/GOT entries inside our own library or ByteHook itself
    bytehook_add_ignore("libreshift_spoofer_native.so");
    bytehook_add_ignore("libbytehook.so");

    int dobby_installed = 0;
    int bytehook_installed = 0;

    // 1. System properties (inline hook for callback to resist dlsym/internal libc bypass)
    install_hook("__system_property_get", reinterpret_cast<void *>(hooked_system_property_get), bytehook_installed);
    if (!install_dobby_hook("libc.so", "__system_property_read_callback",
                            reinterpret_cast<void *>(dobby_hooked_prop_read_cb),
                            reinterpret_cast<void **>(&g_dobby_orig_prop_read_cb),
                            dobby_installed)) {
        install_hook("__system_property_read_callback", reinterpret_cast<void *>(hooked_system_property_read_callback), bytehook_installed);
    }
    install_hook("__system_property_read", reinterpret_cast<void *>(hooked_system_property_read), bytehook_installed);

    // 2. Native GPU (GLES / EGL / Vulkan)
    install_hook("glGetString", reinterpret_cast<void *>(hooked_glGetString), bytehook_installed);
    install_hook("eglQueryString", reinterpret_cast<void *>(hooked_eglQueryString), bytehook_installed);
    install_hook("vkGetPhysicalDeviceProperties", reinterpret_cast<void *>(hooked_vkGetPhysicalDeviceProperties), bytehook_installed);

    // 3. /proc & Root path stealth (Dobby inline hooks on critical libc entry points, ByteHook fallback)
    if (!install_dobby_hook("libc.so", "openat",
                            reinterpret_cast<void *>(dobby_hooked_openat),
                            reinterpret_cast<void **>(&g_dobby_orig_openat),
                            dobby_installed)) {
        install_hook("openat", reinterpret_cast<void *>(hooked_openat), bytehook_installed);
    }
    install_hook("open", reinterpret_cast<void *>(hooked_open), bytehook_installed);
    install_hook("fopen", reinterpret_cast<void *>(hooked_fopen), bytehook_installed);
    install_hook("access", reinterpret_cast<void *>(hooked_access), bytehook_installed);
    install_hook("faccessat", reinterpret_cast<void *>(hooked_faccessat), bytehook_installed);
    install_hook("stat", reinterpret_cast<void *>(hooked_stat), bytehook_installed);
    install_hook("lstat", reinterpret_cast<void *>(hooked_lstat), bytehook_installed);
    install_hook("fstatat", reinterpret_cast<void *>(hooked_fstatat), bytehook_installed);
    install_hook("readlink", reinterpret_cast<void *>(hooked_readlink), bytehook_installed);
    if (!install_dobby_hook("libc.so", "readlinkat",
                            reinterpret_cast<void *>(dobby_hooked_readlinkat),
                            reinterpret_cast<void **>(&g_dobby_orig_readlinkat),
                            dobby_installed)) {
        install_hook("readlinkat", reinterpret_cast<void *>(hooked_readlinkat), bytehook_installed);
    }
    install_hook("close", reinterpret_cast<void *>(hooked_close), bytehook_installed);
    install_hook("dup", reinterpret_cast<void *>(hooked_dup), bytehook_installed);
    install_hook("dup2", reinterpret_cast<void *>(hooked_dup2), bytehook_installed);
    install_hook("dup3", reinterpret_cast<void *>(hooked_dup3), bytehook_installed);
    install_hook("fcntl", reinterpret_cast<void *>(hooked_fcntl), bytehook_installed);
    if (!install_dobby_hook("libc.so", "fstat",
                            reinterpret_cast<void *>(dobby_hooked_fstat),
                            reinterpret_cast<void **>(&g_dobby_orig_fstat),
                            dobby_installed)) {
        install_hook("fstat", reinterpret_cast<void *>(hooked_fstat), bytehook_installed);
    }
    if (!install_dobby_hook("libc.so", "fstatfs",
                            reinterpret_cast<void *>(dobby_hooked_fstatfs),
                            reinterpret_cast<void **>(&g_dobby_orig_fstatfs),
                            dobby_installed)) {
        install_hook("fstatfs", reinterpret_cast<void *>(hooked_fstatfs), bytehook_installed);
    }

    // 4. Kernel uname sanitization
    install_hook("uname", reinterpret_cast<void *>(hooked_uname), bytehook_installed);

    g_hooks_installed = ((dobby_installed + bytehook_installed) > 0);
    if (g_hooks_installed) {
        LOGI("Native Spoofer 2.0 installed %d Dobby inline + %d ByteHook PLT/GOT hooks (Dobby %s)",
             dobby_installed, bytehook_installed, DobbyGetVersion() ? DobbyGetVersion() : "static");
    }
}

} // namespace

extern "C" JNIEXPORT jstring JNICALL
Java_ox_fzer0x_snakeloader_xposed_FingerprintSpooferHook_nativeDobbyGetVersion(
        JNIEnv *env,
        jclass /* clazz */) {
    const char *ver = DobbyGetVersion();
    return env->NewStringUTF(ver ? ver : "unknown");
}

extern "C" JNIEXPORT jboolean JNICALL
Java_ox_fzer0x_snakeloader_xposed_FingerprintSpooferHook_nativeDobbyPatchCode(
        JNIEnv *env,
        jclass /* clazz */,
        jstring moduleName,
        jlong rva,
        jbyteArray patchBytes) {
    if (!moduleName || !patchBytes || rva < 0) return JNI_FALSE;

    const char *mod_cstr = env->GetStringUTFChars(moduleName, nullptr);
    if (!mod_cstr) return JNI_FALSE;
    uintptr_t base = find_module_base(mod_cstr);
    env->ReleaseStringUTFChars(moduleName, mod_cstr);
    if (base == 0) return JNI_FALSE;

    jsize len = env->GetArrayLength(patchBytes);
    if (len <= 0) return JNI_FALSE;
    std::vector<uint8_t> buf(static_cast<size_t>(len));
    env->GetByteArrayRegion(patchBytes, 0, len, reinterpret_cast<jbyte *>(buf.data()));

    void *target = reinterpret_cast<void *>(base + static_cast<uintptr_t>(rva));
    int rc = DobbyCodePatch(target, buf.data(), static_cast<uint32_t>(len));
    return (rc == 0) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_ox_fzer0x_snakeloader_xposed_FingerprintSpooferHook_initNativeSpoofer(
        JNIEnv *env,
        jclass /* clazz */,
        jstring brand,
        jstring manufacturer,
        jstring model,
        jstring product,
        jstring device,
        jstring board,
        jstring hardware,
        jstring fingerprint,
        jstring serial,
        jstring releaseVersion,
        jint sdkInt,
        jstring securityPatch,
        jstring glVendor,
        jstring glRenderer,
        jboolean spoofGpu,
        jboolean hideProcAndRoot,
        jboolean spoofVerifiedBoot) {

    auto get_str = [&](jstring jstr) -> std::string {
        if (!jstr) return "";
        const char *c_str = env->GetStringUTFChars(jstr, nullptr);
        std::string s = c_str ? c_str : "";
        if (c_str) env->ReleaseStringUTFChars(jstr, c_str);
        return s;
    };

    {
        std::lock_guard<std::mutex> lock(g_config_mutex);
        g_config.brand = get_str(brand);
        g_config.manufacturer = get_str(manufacturer);
        g_config.model = get_str(model);
        g_config.product = get_str(product);
        g_config.device = get_str(device);
        g_config.board = get_str(board);
        g_config.hardware = get_str(hardware);
        g_config.fingerprint = get_str(fingerprint);
        g_config.serial = get_str(serial);
        g_config.releaseVersion = get_str(releaseVersion);
        g_config.sdkInt = std::to_string(sdkInt);
        g_config.securityPatch = get_str(securityPatch);
        g_config.glVendor = get_str(glVendor);
        g_config.glRenderer = get_str(glRenderer);

        std::memset(g_gl_vendor_buf, 0, sizeof(g_gl_vendor_buf));
        std::strncpy(g_gl_vendor_buf, g_config.glVendor.c_str(), sizeof(g_gl_vendor_buf) - 1);

        std::memset(g_gl_renderer_buf, 0, sizeof(g_gl_renderer_buf));
        std::strncpy(g_gl_renderer_buf, g_config.glRenderer.c_str(), sizeof(g_gl_renderer_buf) - 1);

        g_vk_vendor_id = infer_vulkan_vendor_id(g_config.glVendor, g_config.glRenderer);

        g_spoof_gpu.store(spoofGpu == JNI_TRUE, std::memory_order_relaxed);
        g_hide_proc_and_root.store(hideProcAndRoot == JNI_TRUE, std::memory_order_relaxed);
        g_spoof_verified_boot.store(spoofVerifiedBoot == JNI_TRUE, std::memory_order_relaxed);
        g_active.store(true, std::memory_order_release);
    }

    LOGI("Native Spoofer 2.0 Configured: %s %s (GPU: %s / %s, ProcHide=%d, VerifiedBoot=%d)",
         g_config.brand.c_str(),
         g_config.model.c_str(),
         g_gl_vendor_buf,
         g_gl_renderer_buf,
         hideProcAndRoot == JNI_TRUE ? 1 : 0,
         spoofVerifiedBoot == JNI_TRUE ? 1 : 0);

    install_native_hooks_once();
}
