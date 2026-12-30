#include <sys/uio.h>
#include <sys/stat.h>
#include <fcntl.h>
#include <unistd.h>
#include <errno.h>

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <iostream>
#include <limits>
#include <sstream>
#include <string>
#include <unordered_map>
#include <vector>

namespace {

enum class ValueType {
    I8,
    I16,
    I32,
    I64,
    F32,
    F64,
    XOR32
};

enum class RegionFilter {
    ANON,
    HEAP,
    DATA,
    ALL_RW
};

struct MemRegion {
    uint64_t start = 0;
    uint64_t end = 0;
    bool is_static_module = false;
    uint64_t module_base = 0;
    std::string label;
};

struct HitRecord {
    uint64_t addr = 0;
    uint64_t raw_bits = 0;
};

struct SessionHeader {
    uint32_t magic = 0x52534D53; // "RSMS"
    uint32_t version = 1;
    uint32_t type_id = 0;
    uint32_t reserved = 0;
    uint64_t count = 0;
};

size_t value_size(ValueType t) {
    switch (t) {
        case ValueType::I8: return 1;
        case ValueType::I16: return 2;
        case ValueType::I32:
        case ValueType::F32:
        case ValueType::XOR32: return 4;
        case ValueType::I64:
        case ValueType::F64: return 8;
    }
    return 4;
}

size_t value_align(ValueType t) {
    switch (t) {
        case ValueType::I8: return 1;
        case ValueType::I16: return 2;
        case ValueType::I32:
        case ValueType::F32:
        case ValueType::XOR32: return 4;
        case ValueType::I64:
        case ValueType::F64: return 4; // 4-byte aligned scan catches packed structs too
    }
    return 4;
}

bool parse_value_type(const std::string &s, ValueType &out) {
    if (s == "i8") { out = ValueType::I8; return true; }
    if (s == "i16") { out = ValueType::I16; return true; }
    if (s == "i32") { out = ValueType::I32; return true; }
    if (s == "i64") { out = ValueType::I64; return true; }
    if (s == "f32") { out = ValueType::F32; return true; }
    if (s == "f64") { out = ValueType::F64; return true; }
    if (s == "xor32") { out = ValueType::XOR32; return true; }
    return false;
}

RegionFilter parse_region_filter(const std::string &s) {
    if (s == "heap") return RegionFilter::HEAP;
    if (s == "data") return RegionFilter::DATA;
    if (s == "all") return RegionFilter::ALL_RW;
    return RegionFilter::ANON;
}

uint64_t parse_u64(const std::string &s) {
    if (s.empty()) return 0;
    int base = (s.rfind("0x", 0) == 0 || s.rfind("0X", 0) == 0) ? 16 : 10;
    return strtoull(s.c_str(), nullptr, base);
}

int64_t parse_i64(const std::string &s) {
    if (s.empty()) return 0;
    int base = (s.rfind("0x", 0) == 0 || s.rfind("0X", 0) == 0) ? 16 : 10;
    return strtoll(s.c_str(), nullptr, base);
}

double parse_f64(const std::string &s) {
    if (s.empty()) return 0.0;
    return strtod(s.c_str(), nullptr);
}

std::string json_escape(const std::string &in) {
    std::string out;
    out.reserve(in.size() + 8);
    for (char c : in) {
        switch (c) {
            case '"': out += "\\\""; break;
            case '\\': out += "\\\\"; break;
            case '\n': out += "\\n"; break;
            case '\r': out += "\\r"; break;
            case '\t': out += "\\t"; break;
            default:
                if (static_cast<unsigned char>(c) >= 0x20) out.push_back(c);
                break;
        }
    }
    return out;
}

std::string hex_u64(uint64_t v) {
    char buf[32];
    snprintf(buf, sizeof(buf), "0x%llx", static_cast<unsigned long long>(v));
    return std::string(buf);
}

uint64_t load_raw_bits(const uint8_t *ptr, ValueType t) {
    uint64_t bits = 0;
    std::memcpy(&bits, ptr, value_size(t));
    return bits;
}

std::string format_value(uint64_t raw_bits, ValueType t, uint64_t addr) {
    char buf[64];
    switch (t) {
        case ValueType::I8: {
            int8_t v = static_cast<int8_t>(raw_bits & 0xFF);
            snprintf(buf, sizeof(buf), "%d", static_cast<int>(v));
            return buf;
        }
        case ValueType::I16: {
            int16_t v = static_cast<int16_t>(raw_bits & 0xFFFF);
            snprintf(buf, sizeof(buf), "%d", static_cast<int>(v));
            return buf;
        }
        case ValueType::I32: {
            int32_t v = static_cast<int32_t>(raw_bits & 0xFFFFFFFFULL);
            snprintf(buf, sizeof(buf), "%d", v);
            return buf;
        }
        case ValueType::XOR32: {
            uint32_t raw = static_cast<uint32_t>(raw_bits & 0xFFFFFFFFULL);
            int32_t decoded = static_cast<int32_t>(raw ^ static_cast<uint32_t>(addr & 0xFFFFFFFFULL));
            snprintf(buf, sizeof(buf), "%d", decoded);
            return buf;
        }
        case ValueType::I64: {
            int64_t v = static_cast<int64_t>(raw_bits);
            snprintf(buf, sizeof(buf), "%lld", static_cast<long long>(v));
            return buf;
        }
        case ValueType::F32: {
            uint32_t u = static_cast<uint32_t>(raw_bits & 0xFFFFFFFFULL);
            float f = 0.0f;
            std::memcpy(&f, &u, sizeof(float));
            snprintf(buf, sizeof(buf), "%.4f", f);
            return buf;
        }
        case ValueType::F64: {
            double d = 0.0;
            std::memcpy(&d, &raw_bits, sizeof(double));
            snprintf(buf, sizeof(buf), "%.6f", d);
            return buf;
        }
    }
    return "0";
}

double to_numeric(uint64_t raw_bits, ValueType t, uint64_t addr) {
    switch (t) {
        case ValueType::I8: return static_cast<double>(static_cast<int8_t>(raw_bits & 0xFF));
        case ValueType::I16: return static_cast<double>(static_cast<int16_t>(raw_bits & 0xFFFF));
        case ValueType::I32: return static_cast<double>(static_cast<int32_t>(raw_bits & 0xFFFFFFFFULL));
        case ValueType::XOR32: {
            uint32_t raw = static_cast<uint32_t>(raw_bits & 0xFFFFFFFFULL);
            return static_cast<double>(static_cast<int32_t>(raw ^ static_cast<uint32_t>(addr & 0xFFFFFFFFULL)));
        }
        case ValueType::I64: return static_cast<double>(static_cast<int64_t>(raw_bits));
        case ValueType::F32: {
            uint32_t u = static_cast<uint32_t>(raw_bits & 0xFFFFFFFFULL);
            float f = 0.0f;
            std::memcpy(&f, &u, sizeof(float));
            return static_cast<double>(f);
        }
        case ValueType::F64: {
            double d = 0.0;
            std::memcpy(&d, &raw_bits, sizeof(double));
            return d;
        }
    }
    return 0.0;
}

bool value_matches_exact(uint64_t raw_bits, ValueType t, uint64_t addr, int64_t target_i, double target_f) {
    switch (t) {
        case ValueType::I8: return static_cast<int8_t>(raw_bits & 0xFF) == static_cast<int8_t>(target_i);
        case ValueType::I16: return static_cast<int16_t>(raw_bits & 0xFFFF) == static_cast<int16_t>(target_i);
        case ValueType::I32: return static_cast<int32_t>(raw_bits & 0xFFFFFFFFULL) == static_cast<int32_t>(target_i);
        case ValueType::XOR32: {
            uint32_t expected = static_cast<uint32_t>(static_cast<int32_t>(target_i)) ^ static_cast<uint32_t>(addr & 0xFFFFFFFFULL);
            return static_cast<uint32_t>(raw_bits & 0xFFFFFFFFULL) == expected;
        }
        case ValueType::I64: return static_cast<int64_t>(raw_bits) == target_i;
        case ValueType::F32: {
            uint32_t u = static_cast<uint32_t>(raw_bits & 0xFFFFFFFFULL);
            float f = 0.0f;
            std::memcpy(&f, &u, sizeof(float));
            if (!std::isfinite(f)) return false;
            return std::fabs(static_cast<double>(f) - target_f) <= 0.01;
        }
        case ValueType::F64: {
            double d = 0.0;
            std::memcpy(&d, &raw_bits, sizeof(double));
            if (!std::isfinite(d)) return false;
            return std::fabs(d - target_f) <= 0.001;
        }
    }
    return false;
}

bool value_in_range(uint64_t raw_bits, ValueType t, uint64_t addr, double lo, double hi) {
    double v = to_numeric(raw_bits, t, addr);
    if (!std::isfinite(v)) return false;
    return v >= lo && v <= hi;
}

// ============================================================================
// High-Speed Memory Reader / Writer (process_vm_readv + /proc/<pid>/mem fallback)
// ============================================================================

class ProcessMemoryAccessor {
public:
    explicit ProcessMemoryAccessor(pid_t pid) : pid_(pid) {}

    ~ProcessMemoryAccessor() {
        if (mem_fd_ >= 0) close(mem_fd_);
    }

    bool read_bytes(uint64_t addr, void *buf, size_t len) {
        if (len == 0) return true;
        if (!vm_read_failed_) {
            struct iovec local_iov{buf, len};
            struct iovec remote_iov{reinterpret_cast<void *>(static_cast<uintptr_t>(addr)), len};
            ssize_t n = process_vm_readv(pid_, &local_iov, 1, &remote_iov, 1, 0);
            if (n == static_cast<ssize_t>(len)) {
                return true;
            }
            if (n < 0 && errno == ENOSYS) {
                vm_read_failed_ = true;
            } else if (n > 0) {
                // Partial read across unmapped page boundary; fall back to /proc/pid/mem check
            } else if (errno == EFAULT || errno == ESRCH) {
                return false;
            }
        }
        if (ensure_mem_fd(O_RDONLY)) {
            ssize_t n = pread64(mem_fd_, buf, len, static_cast<off64_t>(addr));
            return n == static_cast<ssize_t>(len);
        }
        return false;
    }

    bool write_bytes(uint64_t addr, const void *buf, size_t len) {
        if (len == 0) return true;
        if (!vm_write_failed_) {
            struct iovec local_iov{const_cast<void *>(buf), len};
            struct iovec remote_iov{reinterpret_cast<void *>(static_cast<uintptr_t>(addr)), len};
            ssize_t n = process_vm_writev(pid_, &local_iov, 1, &remote_iov, 1, 0);
            if (n == static_cast<ssize_t>(len)) {
                return true;
            }
            if (n < 0 && errno == ENOSYS) {
                vm_write_failed_ = true;
            }
        }
        if (ensure_mem_fd(O_RDWR)) {
            ssize_t n = pwrite64(mem_fd_, buf, len, static_cast<off64_t>(addr));
            return n == static_cast<ssize_t>(len);
        }
        return false;
    }

private:
    bool ensure_mem_fd(int mode) {
        if (mem_fd_ >= 0 && (mem_mode_ == O_RDWR || mode == O_RDONLY)) {
            return true;
        }
        if (mem_fd_ >= 0) {
            close(mem_fd_);
            mem_fd_ = -1;
        }
        char path[64];
        snprintf(path, sizeof(path), "/proc/%d/mem", static_cast<int>(pid_));
        mem_fd_ = open(path, mode | O_CLOEXEC);
        mem_mode_ = mode;
        return mem_fd_ >= 0;
    }

    pid_t pid_;
    int mem_fd_ = -1;
    int mem_mode_ = O_RDONLY;
    bool vm_read_failed_ = false;
    bool vm_write_failed_ = false;
};

// ============================================================================
// /proc/<pid>/maps Region Enumeration
// ============================================================================

static bool is_unsafe_device_mapping(const std::string &path) {
    return path.rfind("/dev/", 0) == 0 ||
           path.find("kgsl") != std::string::npos ||
           path.find("mali") != std::string::npos ||
           path.find("dmabuf") != std::string::npos ||
           path.find("[vvar]") != std::string::npos ||
           path.find("[vdso]") != std::string::npos;
}

static std::string basename_of(const std::string &path) {
    size_t slash = path.find_last_of('/');
    return (slash == std::string::npos) ? path : path.substr(slash + 1);
}

static std::vector<MemRegion> parse_regions(pid_t pid, RegionFilter filter, bool include_module_bases = false) {
    char maps_path[64];
    snprintf(maps_path, sizeof(maps_path), "/proc/%d/maps", static_cast<int>(pid));
    std::ifstream file(maps_path);
    std::vector<MemRegion> regions;
    if (!file.is_open()) return regions;

    std::unordered_map<std::string, uint64_t> first_module_base;
    std::string line;
    while (std::getline(file, line)) {
        uint64_t start = 0, end = 0;
        char perms[8] = {0};
        unsigned long long offset = 0;
        unsigned int dev_maj = 0, dev_min = 0;
        unsigned long long inode = 0;
        int path_pos = 0;

        if (sscanf(line.c_str(), "%llx-%llx %7s %llx %x:%x %llu %n",
                   reinterpret_cast<unsigned long long *>(&start),
                   reinterpret_cast<unsigned long long *>(&end),
                   perms, &offset, &dev_maj, &dev_min, &inode, &path_pos) < 7) {
            continue;
        }

        std::string path;
        if (path_pos > 0 && static_cast<size_t>(path_pos) < line.size()) {
            path = line.substr(static_cast<size_t>(path_pos));
            size_t first = path.find_first_not_of(" \t");
            path = (first == std::string::npos) ? "" : path.substr(first);
        }

        if (!path.empty() && path.size() >= 3 && path.compare(path.size() - 3, 3, ".so") == 0) {
            if (first_module_base.find(path) == first_module_base.end()) {
                first_module_base[path] = start;
            }
        }

        // Only scan readable+writable private mappings (rw-p)
        if (perms[0] != 'r' || perms[1] != 'w' || perms[3] != 'p') continue;
        if (end <= start || (end - start) > 256ULL * 1024ULL * 1024ULL) continue;
        if (is_unsafe_device_mapping(path)) continue;

        bool is_so_data = !path.empty() && path.size() >= 3 &&
                          path.compare(path.size() - 3, 3, ".so") == 0;
        bool is_heap = (path == "[heap]" || path.find("libc_malloc") != std::string::npos ||
                        path.find("scudo") != std::string::npos);
        bool is_anon = path.empty() || path.rfind("[anon:", 0) == 0 ||
                       path.find("dalvik-main") != std::string::npos ||
                       path.find("dalvik-large") != std::string::npos || is_heap;

        bool match = false;
        switch (filter) {
            case RegionFilter::ANON: match = is_anon; break;
            case RegionFilter::HEAP: match = is_heap; break;
            case RegionFilter::DATA: match = is_so_data; break;
            case RegionFilter::ALL_RW: match = true; break;
        }
        if (!match && !include_module_bases) continue;
        if (!match) continue;

        MemRegion r;
        r.start = start;
        r.end = end;
        r.is_static_module = is_so_data;
        if (is_so_data) {
            auto it = first_module_base.find(path);
            r.module_base = (it != first_module_base.end()) ? it->second : start;
            r.label = basename_of(path);
        } else {
            r.label = path.empty() ? "[anon]" : path;
        }
        regions.push_back(std::move(r));
    }
    return regions;
}

static std::string find_region_label(const std::vector<MemRegion> &regions, uint64_t addr) {
    for (const auto &r : regions) {
        if (addr >= r.start && addr < r.end) {
            return r.label;
        }
    }
    return "[anon]";
}

static bool save_session(const std::string &path, ValueType t, const std::vector<HitRecord> &hits) {
    std::string tmp = path + ".tmp";
    FILE *f = fopen(tmp.c_str(), "wb");
    if (!f) return false;
    SessionHeader hdr;
    hdr.type_id = static_cast<uint32_t>(t);
    hdr.count = hits.size();
    bool ok = fwrite(&hdr, sizeof(hdr), 1, f) == 1;
    if (ok && !hits.empty()) {
        ok = fwrite(hits.data(), sizeof(HitRecord), hits.size(), f) == hits.size();
    }
    fclose(f);
    if (ok && rename(tmp.c_str(), path.c_str()) == 0) {
        return true;
    }
    unlink(tmp.c_str());
    return false;
}

static bool load_session(const std::string &path, ValueType &out_type, std::vector<HitRecord> &out_hits) {
    FILE *f = fopen(path.c_str(), "rb");
    if (!f) return false;
    SessionHeader hdr{};
    if (fread(&hdr, sizeof(hdr), 1, f) != 1 || hdr.magic != 0x52534D53) {
        fclose(f);
        return false;
    }
    out_type = static_cast<ValueType>(hdr.type_id);
    if (hdr.count > 20000000ULL) {
        fclose(f);
        return false;
    }
    out_hits.resize(static_cast<size_t>(hdr.count));
    if (hdr.count > 0) {
        size_t got = fread(out_hits.data(), sizeof(HitRecord), static_cast<size_t>(hdr.count), f);
        out_hits.resize(got);
    }
    fclose(f);
    return true;
}

// ============================================================================
// Commands: scan, refine, read, write, ptrscan
// ============================================================================

static int cmd_scan(const std::unordered_map<std::string, std::string> &args) {
    pid_t pid = static_cast<pid_t>(parse_i64(args.at("--pid")));
    ValueType vtype = ValueType::I32;
    if (!parse_value_type(args.count("--type") ? args.at("--type") : "i32", vtype)) {
        std::cout << "{\"ok\":false,\"error\":\"Invalid value type\"}\n";
        return 1;
    }
    std::string mode = args.count("--mode") ? args.at("--mode") : "exact";
    RegionFilter rfilter = parse_region_filter(args.count("--region") ? args.at("--region") : "anon");
    std::string session_file = args.count("--session") ? args.at("--session") : "";
    size_t limit = args.count("--limit") ? static_cast<size_t>(parse_u64(args.at("--limit"))) : 200;
    if (limit == 0 || limit > 2000) limit = 200;

    int64_t val_i = args.count("--val") ? parse_i64(args.at("--val")) : 0;
    double val_f = args.count("--val") ? parse_f64(args.at("--val")) : 0.0;
    double val2_f = args.count("--val2") ? parse_f64(args.at("--val2")) : val_f;
    double lo = std::min(val_f, val2_f);
    double hi = std::max(val_f, val2_f);

    auto regions = parse_regions(pid, rfilter);
    if (regions.empty()) {
        std::cout << "{\"ok\":false,\"error\":\"No readable/writable regions found for PID (check root or process state)\"}\n";
        return 1;
    }

    ProcessMemoryAccessor mem(pid);
    const size_t vsz = value_size(vtype);
    const size_t align = value_align(vtype);
    constexpr size_t kChunkSize = 2 * 1024 * 1024;
    constexpr size_t kMaxStoredHits = 2000000;
    std::vector<uint8_t> buf(kChunkSize);
    std::vector<HitRecord> hits;
    hits.reserve(4096);

    uint64_t scanned_bytes = 0;
    bool truncated = false;

    for (const auto &reg : regions) {
        if (truncated) break;
        for (uint64_t cursor = reg.start; cursor < reg.end; cursor += kChunkSize) {
            size_t to_read = static_cast<size_t>(std::min<uint64_t>(kChunkSize, reg.end - cursor));
            if (to_read < vsz) break;
            if (!mem.read_bytes(cursor, buf.data(), to_read)) continue;
            scanned_bytes += to_read;

            for (size_t off = 0; off + vsz <= to_read; off += align) {
                uint64_t addr = cursor + off;
                uint64_t raw_bits = load_raw_bits(buf.data() + off, vtype);

                bool matched = false;
                if (mode == "exact") {
                    matched = value_matches_exact(raw_bits, vtype, addr, val_i, val_f);
                } else if (mode == "range") {
                    matched = value_in_range(raw_bits, vtype, addr, lo, hi);
                } else if (mode == "unknown") {
                    matched = true;
                }

                if (matched) {
                    hits.push_back(HitRecord{addr, raw_bits});
                    if (hits.size() >= kMaxStoredHits) {
                        truncated = true;
                        break;
                    }
                }
            }
            if (truncated) break;
        }
    }

    if (!session_file.empty()) {
        save_session(session_file, vtype, hits);
    }

    std::cout << "{\"ok\":true,\"totalCount\":" << hits.size()
              << ",\"scannedBytes\":" << scanned_bytes
              << ",\"regionCount\":" << regions.size()
              << ",\"truncated\":" << (truncated ? "true" : "false")
              << ",\"results\":[";

    size_t emit_n = std::min(limit, hits.size());
    for (size_t i = 0; i < emit_n; ++i) {
        if (i > 0) std::cout << ",";
        std::string reg_label = find_region_label(regions, hits[i].addr);
        std::string val_str = format_value(hits[i].raw_bits, vtype, hits[i].addr);
        std::cout << "{\"addr\":\"" << hex_u64(hits[i].addr)
                  << "\",\"value\":\"" << json_escape(val_str)
                  << "\",\"prev\":\"" << json_escape(val_str)
                  << "\",\"region\":\"" << json_escape(reg_label) << "\"}";
    }
    std::cout << "]}\n";
    return 0;
}

static int cmd_refine(const std::unordered_map<std::string, std::string> &args) {
    pid_t pid = static_cast<pid_t>(parse_i64(args.at("--pid")));
    std::string session_file = args.at("--session");
    std::string mode = args.count("--mode") ? args.at("--mode") : "exact";
    size_t limit = args.count("--limit") ? static_cast<size_t>(parse_u64(args.at("--limit"))) : 200;
    if (limit == 0 || limit > 2000) limit = 200;

    ValueType vtype = ValueType::I32;
    std::vector<HitRecord> prev_hits;
    if (!load_session(session_file, vtype, prev_hits)) {
        std::cout << "{\"ok\":false,\"error\":\"No active scan session found. Run First Scan first.\"}\n";
        return 1;
    }

    int64_t val_i = args.count("--val") ? parse_i64(args.at("--val")) : 0;
    double val_f = args.count("--val") ? parse_f64(args.at("--val")) : 0.0;
    double val2_f = args.count("--val2") ? parse_f64(args.at("--val2")) : val_f;
    double lo = std::min(val_f, val2_f);
    double hi = std::max(val_f, val2_f);

    auto regions = parse_regions(pid, RegionFilter::ALL_RW);
    ProcessMemoryAccessor mem(pid);
    const size_t vsz = value_size(vtype);

    std::vector<HitRecord> next_hits;
    std::vector<uint64_t> prev_bits_for_next;
    next_hits.reserve(std::min<size_t>(prev_hits.size(), 4096));

    // Coalesce nearby addresses within 64 KiB windows to minimize process_vm_readv syscalls
    constexpr uint64_t kWindowSpan = 65536;
    std::vector<uint8_t> window_buf(kWindowSpan + 16);

    size_t idx = 0;
    while (idx < prev_hits.size()) {
        uint64_t win_start = prev_hits[idx].addr;
        size_t end_idx = idx + 1;
        while (end_idx < prev_hits.size() &&
               prev_hits[end_idx].addr >= win_start &&
               (prev_hits[end_idx].addr - win_start) + vsz <= kWindowSpan) {
            ++end_idx;
        }
        uint64_t win_end = prev_hits[end_idx - 1].addr + vsz;
        size_t win_len = static_cast<size_t>(win_end - win_start);

        bool batch_ok = (end_idx - idx > 1) && mem.read_bytes(win_start, window_buf.data(), win_len);

        for (size_t k = idx; k < end_idx; ++k) {
            uint64_t addr = prev_hits[k].addr;
            uint64_t old_bits = prev_hits[k].raw_bits;
            uint64_t new_bits = 0;

            if (batch_ok) {
                new_bits = load_raw_bits(window_buf.data() + (addr - win_start), vtype);
            } else {
                uint8_t tmp[8] = {0};
                if (!mem.read_bytes(addr, tmp, vsz)) continue;
                new_bits = load_raw_bits(tmp, vtype);
            }

            bool keep = false;
            if (mode == "exact") {
                keep = value_matches_exact(new_bits, vtype, addr, val_i, val_f);
            } else if (mode == "range") {
                keep = value_in_range(new_bits, vtype, addr, lo, hi);
            } else if (mode == "changed") {
                keep = (new_bits != old_bits);
            } else if (mode == "unchanged") {
                keep = (new_bits == old_bits);
            } else if (mode == "increased") {
                keep = to_numeric(new_bits, vtype, addr) > to_numeric(old_bits, vtype, addr);
            } else if (mode == "decreased") {
                keep = to_numeric(new_bits, vtype, addr) < to_numeric(old_bits, vtype, addr);
            }

            if (keep) {
                next_hits.push_back(HitRecord{addr, new_bits});
                if (prev_bits_for_next.size() < limit) {
                    prev_bits_for_next.push_back(old_bits);
                }
            }
        }
        idx = end_idx;
    }

    save_session(session_file, vtype, next_hits);

    std::cout << "{\"ok\":true,\"totalCount\":" << next_hits.size() << ",\"results\":[";
    size_t emit_n = std::min(limit, next_hits.size());
    for (size_t i = 0; i < emit_n; ++i) {
        if (i > 0) std::cout << ",";
        std::string reg_label = find_region_label(regions, next_hits[i].addr);
        std::string curr_str = format_value(next_hits[i].raw_bits, vtype, next_hits[i].addr);
        std::string prev_str = (i < prev_bits_for_next.size())
                ? format_value(prev_bits_for_next[i], vtype, next_hits[i].addr)
                : curr_str;
        std::cout << "{\"addr\":\"" << hex_u64(next_hits[i].addr)
                  << "\",\"value\":\"" << json_escape(curr_str)
                  << "\",\"prev\":\"" << json_escape(prev_str)
                  << "\",\"region\":\"" << json_escape(reg_label) << "\"}";
    }
    std::cout << "]}\n";
    return 0;
}

static int cmd_write(const std::unordered_map<std::string, std::string> &args) {
    pid_t pid = static_cast<pid_t>(parse_i64(args.at("--pid")));
    ValueType vtype = ValueType::I32;
    if (!parse_value_type(args.count("--type") ? args.at("--type") : "i32", vtype)) {
        std::cout << "{\"ok\":false,\"error\":\"Invalid value type\"}\n";
        return 1;
    }
    uint64_t addr = parse_u64(args.at("--addr"));
    std::string val_str = args.at("--val");

    uint8_t raw[8] = {0};
    switch (vtype) {
        case ValueType::I8: {
            int8_t v = static_cast<int8_t>(parse_i64(val_str));
            std::memcpy(raw, &v, 1);
            break;
        }
        case ValueType::I16: {
            int16_t v = static_cast<int16_t>(parse_i64(val_str));
            std::memcpy(raw, &v, 2);
            break;
        }
        case ValueType::I32: {
            int32_t v = static_cast<int32_t>(parse_i64(val_str));
            std::memcpy(raw, &v, 4);
            break;
        }
        case ValueType::XOR32: {
            uint32_t v = static_cast<uint32_t>(static_cast<int32_t>(parse_i64(val_str))) ^
                         static_cast<uint32_t>(addr & 0xFFFFFFFFULL);
            std::memcpy(raw, &v, 4);
            break;
        }
        case ValueType::I64: {
            int64_t v = parse_i64(val_str);
            std::memcpy(raw, &v, 8);
            break;
        }
        case ValueType::F32: {
            float v = static_cast<float>(parse_f64(val_str));
            std::memcpy(raw, &v, 4);
            break;
        }
        case ValueType::F64: {
            double v = parse_f64(val_str);
            std::memcpy(raw, &v, 8);
            break;
        }
    }

    ProcessMemoryAccessor mem(pid);
    bool wrote = mem.write_bytes(addr, raw, value_size(vtype));
    if (!wrote) {
        std::cout << "{\"ok\":false,\"error\":\"process_vm_writev/mem write failed at " << hex_u64(addr) << "\"}\n";
        return 1;
    }

    uint8_t verify[8] = {0};
    mem.read_bytes(addr, verify, value_size(vtype));
    uint64_t readback = load_raw_bits(verify, vtype);

    std::cout << "{\"ok\":true,\"addr\":\"" << hex_u64(addr)
              << "\",\"value\":\"" << json_escape(format_value(readback, vtype, addr)) << "\"}\n";
    return 0;
}

static int cmd_read(const std::unordered_map<std::string, std::string> &args) {
    pid_t pid = static_cast<pid_t>(parse_i64(args.at("--pid")));
    ValueType vtype = ValueType::I32;
    if (!parse_value_type(args.count("--type") ? args.at("--type") : "i32", vtype)) {
        std::cout << "{\"ok\":false,\"error\":\"Invalid value type\"}\n";
        return 1;
    }
    std::string addrs_csv = args.at("--addrs");
    ProcessMemoryAccessor mem(pid);
    size_t vsz = value_size(vtype);

    std::cout << "{\"ok\":true,\"values\":[";
    std::stringstream ss(addrs_csv);
    std::string token;
    bool first = true;
    while (std::getline(ss, token, ',')) {
        if (token.empty()) continue;
        uint64_t addr = parse_u64(token);
        uint8_t buf[8] = {0};
        if (!mem.read_bytes(addr, buf, vsz)) continue;
        uint64_t bits = load_raw_bits(buf, vtype);
        if (!first) std::cout << ",";
        first = false;
        std::cout << "{\"addr\":\"" << hex_u64(addr)
                  << "\",\"value\":\"" << json_escape(format_value(bits, vtype, addr)) << "\"}";
    }
    std::cout << "]}\n";
    return 0;
}

// ============================================================================
// Multi-Level Static Pointer-Chain Finder (BFS from Target -> Static .so .data)
// ============================================================================

struct PtrEntry {
    uint64_t ptr_val;   // Value pointed to
    uint64_t ptr_addr;  // Where this pointer lives
    int32_t region_idx; // Index in regions[]
};

struct PointerChain {
    std::string module_name;
    uint64_t base_rva;
    std::vector<uint64_t> offsets;
};

static int cmd_ptrscan(const std::unordered_map<std::string, std::string> &args) {
    pid_t pid = static_cast<pid_t>(parse_i64(args.at("--pid")));
    uint64_t target_addr = parse_u64(args.at("--target"));
    int max_depth = args.count("--depth") ? static_cast<int>(parse_i64(args.at("--depth"))) : 2;
    if (max_depth < 1) max_depth = 1;
    if (max_depth > 3) max_depth = 3;

    uint64_t max_offset = args.count("--max-offset") ? parse_u64(args.at("--max-offset")) : 0x1000;
    if (max_offset > 0x10000) max_offset = 0x10000;

    size_t max_results = args.count("--max-results") ? static_cast<size_t>(parse_u64(args.at("--max-results"))) : 60;
    if (max_results == 0 || max_results > 500) max_results = 60;

    std::string module_filter = args.count("--module") ? args.at("--module") : "";

    auto regions = parse_regions(pid, RegionFilter::ALL_RW);
    if (regions.empty()) {
        std::cout << "{\"ok\":false,\"error\":\"No rw-p regions available for pointer scan\"}\n";
        return 1;
    }

    uint64_t min_valid_addr = std::numeric_limits<uint64_t>::max();
    uint64_t max_valid_addr = 0;
    for (const auto &r : regions) {
        if (r.start < min_valid_addr) min_valid_addr = r.start;
        if (r.end > max_valid_addr) max_valid_addr = r.end;
    }

    // Build sorted pointer index over rw-p memory
    constexpr size_t kPtrSize = sizeof(void *);
    constexpr size_t kChunkSize = 1024 * 1024;
    constexpr size_t kMaxIndexedPtrs = 4000000;
    std::vector<uint8_t> buf(kChunkSize);
    std::vector<PtrEntry> ptr_index;
    ptr_index.reserve(65536);

    ProcessMemoryAccessor mem(pid);

    for (int32_t r_idx = 0; r_idx < static_cast<int32_t>(regions.size()); ++r_idx) {
        const auto &reg = regions[r_idx];
        if (ptr_index.size() >= kMaxIndexedPtrs) break;
        for (uint64_t cursor = reg.start; cursor < reg.end; cursor += kChunkSize) {
            size_t to_read = static_cast<size_t>(std::min<uint64_t>(kChunkSize, reg.end - cursor));
            if (to_read < kPtrSize) break;
            if (!mem.read_bytes(cursor, buf.data(), to_read)) continue;

            for (size_t off = 0; off + kPtrSize <= to_read; off += kPtrSize) {
                uint64_t val = 0;
                if (kPtrSize == 8) {
                    std::memcpy(&val, buf.data() + off, 8);
                    // Strip ARM64 TBI (Top-Byte-Ignore / MTE tag bits)
                    val &= 0x00FFFFFFFFFFFFFFULL;
                } else {
                    uint32_t v32 = 0;
                    std::memcpy(&v32, buf.data() + off, 4);
                    val = v32;
                }

                if (val >= min_valid_addr && val < max_valid_addr && (val & 0x3) == 0) {
                    ptr_index.push_back(PtrEntry{val, cursor + off, r_idx});
                    if (ptr_index.size() >= kMaxIndexedPtrs) break;
                }
            }
            if (ptr_index.size() >= kMaxIndexedPtrs) break;
        }
    }

    std::sort(ptr_index.begin(), ptr_index.end(), [](const PtrEntry &a, const PtrEntry &b) {
        return a.ptr_val < b.ptr_val;
    });

    // Reverse BFS from target_addr up to max_depth
    struct FrontierNode {
        uint64_t addr;
        std::vector<uint64_t> offsets_reversed;
    };

    std::vector<FrontierNode> frontier;
    frontier.push_back(FrontierNode{target_addr, {}});
    std::vector<PointerChain> chains;

    for (int depth = 1; depth <= max_depth && !frontier.empty() && chains.size() < max_results; ++depth) {
        std::vector<FrontierNode> next_frontier;
        next_frontier.reserve(256);

        for (const auto &node : frontier) {
            if (chains.size() >= max_results) break;

            uint64_t lo = (node.addr > max_offset) ? (node.addr - max_offset) : 0;
            uint64_t hi = node.addr;

            auto it = std::lower_bound(
                    ptr_index.begin(), ptr_index.end(), lo,
                    [](const PtrEntry &e, uint64_t v) { return e.ptr_val < v; }
            );

            size_t branch_budget = 64;
            for (; it != ptr_index.end() && it->ptr_val <= hi && branch_budget > 0; ++it) {
                uint64_t delta = node.addr - it->ptr_val;
                const auto &reg = regions[it->region_idx];

                std::vector<uint64_t> new_rev = node.offsets_reversed;
                new_rev.push_back(delta);

                if (reg.is_static_module) {
                    if (module_filter.empty() || reg.label.find(module_filter) != std::string::npos) {
                        PointerChain ch;
                        ch.module_name = reg.label;
                        ch.base_rva = it->ptr_addr - reg.module_base;
                        ch.offsets.assign(new_rev.rbegin(), new_rev.rend());
                        chains.push_back(std::move(ch));
                        if (chains.size() >= max_results) break;
                    }
                } else if (depth < max_depth && next_frontier.size() < 512) {
                    next_frontier.push_back(FrontierNode{it->ptr_addr, std::move(new_rev)});
                    --branch_budget;
                }
            }
        }
        frontier = std::move(next_frontier);
    }

    std::cout << "{\"ok\":true,\"indexedPointers\":" << ptr_index.size()
              << ",\"chainCount\":" << chains.size() << ",\"chains\":[";
    for (size_t i = 0; i < chains.size(); ++i) {
        if (i > 0) std::cout << ",";
        std::cout << "{\"module\":\"" << json_escape(chains[i].module_name)
                  << "\",\"baseRva\":\"" << hex_u64(chains[i].base_rva)
                  << "\",\"offsets\":[";
        for (size_t j = 0; j < chains[i].offsets.size(); ++j) {
            if (j > 0) std::cout << ",";
            std::cout << "\"" << hex_u64(chains[i].offsets[j]) << "\"";
        }
        std::cout << "]}";
    }
    std::cout << "]}\n";
    return 0;
}

} // namespace

int main(int argc, char **argv) {
    if (argc < 2) {
        std::cout << "{\"ok\":false,\"error\":\"Usage: memscan <scan|refine|read|write|ptrscan|version> [--key val]\"}\n";
        return 1;
    }

    std::string cmd = argv[1];
    if (cmd == "version") {
        std::cout << "{\"ok\":true,\"version\":\"ReShift Native MemScan 1.0 (process_vm_readv)\",\"ptrSize\":"
                  << sizeof(void *) << "}\n";
        return 0;
    }

    std::unordered_map<std::string, std::string> args;
    for (int i = 2; i + 1 < argc; i += 2) {
        args[argv[i]] = argv[i + 1];
    }

    if (cmd == "scan") return cmd_scan(args);
    if (cmd == "refine") return cmd_refine(args);
    if (cmd == "read") return cmd_read(args);
    if (cmd == "write") return cmd_write(args);
    if (cmd == "ptrscan") return cmd_ptrscan(args);

    std::cout << "{\"ok\":false,\"error\":\"Unknown command: " << json_escape(cmd) << "\"}\n";
    return 1;
}
