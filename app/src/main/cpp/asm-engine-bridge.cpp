#include <jni.h>
#include <android/log.h>
#include <capstone/capstone.h>
#include <keystone/keystone.h>

#include <cstdint>
#include <cstdio>
#include <cstring>
#include <mutex>
#include <sstream>
#include <string>
#include <unordered_map>
#include <vector>

#define LOG_TAG "ReShiftAsmEngine"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

// Must stay in sync with NativeAsmEngine.AsmArch in Kotlin
constexpr jint kArchArm64 = 0;
constexpr jint kArchArm32 = 1;
constexpr jint kArchThumb = 2;
constexpr jint kArchX86 = 3;
constexpr jint kArchX86_64 = 4;

struct CapstonePool {
    std::mutex mutex;
    std::unordered_map<jint, csh> handles;

    bool get_handle(jint arch_id, csh &out_handle) {
        auto it = handles.find(arch_id);
        if (it != handles.end()) {
            out_handle = it->second;
            return true;
        }

        cs_arch arch;
        cs_mode mode;
        switch (arch_id) {
            case kArchArm64:
                arch = CS_ARCH_ARM64;
                mode = CS_MODE_ARM;
                break;
            case kArchArm32:
                arch = CS_ARCH_ARM;
                mode = CS_MODE_ARM;
                break;
            case kArchThumb:
                arch = CS_ARCH_ARM;
                mode = CS_MODE_THUMB;
                break;
            case kArchX86:
                arch = CS_ARCH_X86;
                mode = CS_MODE_32;
                break;
            case kArchX86_64:
                arch = CS_ARCH_X86;
                mode = CS_MODE_64;
                break;
            default:
                return false;
        }

        csh handle = 0;
        if (cs_open(arch, mode, &handle) != CS_ERR_OK) {
            LOGE("cs_open failed for arch_id=%d", arch_id);
            return false;
        }
        cs_option(handle, CS_OPT_DETAIL, CS_OPT_ON);
        handles[arch_id] = handle;
        out_handle = handle;
        return true;
    }

    ~CapstonePool() {
        for (auto &kv : handles) {
            cs_close(&kv.second);
        }
        handles.clear();
    }
};

struct KeystonePool {
    std::mutex mutex;
    std::unordered_map<jint, ks_engine *> handles;

    bool get_handle(jint arch_id, ks_engine *&out_engine) {
        auto it = handles.find(arch_id);
        if (it != handles.end()) {
            out_engine = it->second;
            return true;
        }

        ks_arch arch;
        int mode;
        switch (arch_id) {
            case kArchArm64:
                arch = KS_ARCH_ARM64;
                mode = KS_MODE_LITTLE_ENDIAN;
                break;
            case kArchArm32:
                arch = KS_ARCH_ARM;
                mode = KS_MODE_ARM | KS_MODE_LITTLE_ENDIAN;
                break;
            case kArchThumb:
                arch = KS_ARCH_ARM;
                mode = KS_MODE_THUMB | KS_MODE_LITTLE_ENDIAN;
                break;
            case kArchX86:
                arch = KS_ARCH_X86;
                mode = KS_MODE_32;
                break;
            case kArchX86_64:
                arch = KS_ARCH_X86;
                mode = KS_MODE_64;
                break;
            default:
                return false;
        }

        ks_engine *ks = nullptr;
        ks_err err = ks_open(arch, mode, &ks);
        if (err != KS_ERR_OK || ks == nullptr) {
            LOGE("ks_open failed for arch_id=%d: %s", arch_id, ks_strerror(err));
            return false;
        }
        handles[arch_id] = ks;
        out_engine = ks;
        return true;
    }

    ~KeystonePool() {
        for (auto &kv : handles) {
            ks_close(kv.second);
        }
        handles.clear();
    }
};

static CapstonePool g_capstone_pool;
static KeystonePool g_keystone_pool;

static bool extract_branch_info(csh handle, const cs_insn &insn, jint arch_id, bool &is_branch, std::string &target_hex) {
    is_branch = false;
    target_hex.clear();

    if (insn.detail == nullptr) return false;

    bool has_branch_group = cs_insn_group(handle, &insn, CS_GRP_JUMP) ||
                            cs_insn_group(handle, &insn, CS_GRP_CALL) ||
                            cs_insn_group(handle, &insn, CS_GRP_BRANCH_RELATIVE);

    if (!has_branch_group) return false;
    is_branch = true;

    if (arch_id == kArchArm64) {
        const cs_arm64 &arm64 = insn.detail->arm64;
        for (uint8_t i = 0; i < arm64.op_count; ++i) {
            if (arm64.operands[i].type == ARM64_OP_IMM) {
                char buf[32];
                snprintf(buf, sizeof(buf), "0x%llx", static_cast<unsigned long long>(arm64.operands[i].imm));
                target_hex = buf;
                return true;
            }
        }
    } else if (arch_id == kArchArm32 || arch_id == kArchThumb) {
        const cs_arm &arm = insn.detail->arm;
        for (uint8_t i = 0; i < arm.op_count; ++i) {
            if (arm.operands[i].type == ARM_OP_IMM) {
                char buf[32];
                snprintf(buf, sizeof(buf), "0x%x", static_cast<unsigned int>(arm.operands[i].imm));
                target_hex = buf;
                return true;
            }
        }
    } else if (arch_id == kArchX86 || arch_id == kArchX86_64) {
        const cs_x86 &x86 = insn.detail->x86;
        for (uint8_t i = 0; i < x86.op_count; ++i) {
            if (x86.operands[i].type == X86_OP_IMM) {
                char buf[32];
                snprintf(buf, sizeof(buf), "0x%llx", static_cast<unsigned long long>(x86.operands[i].imm));
                target_hex = buf;
                return true;
            }
        }
    }

    return true;
}

static std::string format_bytes_spaced(const uint8_t *bytes, size_t size) {
    std::string out;
    out.reserve(size * 3);
    char hex[4];
    for (size_t i = 0; i < size; ++i) {
        if (i > 0) out.push_back(' ');
        snprintf(hex, sizeof(hex), "%02X", bytes[i]);
        out.append(hex);
    }
    return out;
}

static std::string format_bytes_compact(const uint8_t *bytes, size_t size) {
    std::string out;
    out.reserve(size * 2);
    char hex[3];
    for (size_t i = 0; i < size; ++i) {
        snprintf(hex, sizeof(hex), "%02X", bytes[i]);
        out.append(hex);
    }
    return out;
}

} // namespace

extern "C" {

JNIEXPORT jstring JNICALL
Java_ox_fzer0x_snakeloader_decompiler_NativeAsmEngine_nativeGetEngineVersions(
        JNIEnv *env,
        jobject /* thiz */) {
    int cs_major = 0, cs_minor = 0;
    cs_version(&cs_major, &cs_minor);

    unsigned int ks_major = 0, ks_minor = 0;
    ks_version(&ks_major, &ks_minor);

    char buf[128];
    snprintf(buf, sizeof(buf), "Capstone %d.%d + Keystone %u.%u", cs_major, cs_minor, ks_major, ks_minor);
    return env->NewStringUTF(buf);
}

JNIEXPORT jobjectArray JNICALL
Java_ox_fzer0x_snakeloader_decompiler_NativeAsmEngine_nativeDisassemble(
        JNIEnv *env,
        jobject /* thiz */,
        jbyteArray j_code,
        jlong base_address,
        jint arch_id,
        jint max_instructions) {

    jclass str_class = env->FindClass("java/lang/String");
    if (!str_class) return nullptr;

    if (!j_code || max_instructions <= 0) {
        return env->NewObjectArray(0, str_class, nullptr);
    }

    jsize code_len = env->GetArrayLength(j_code);
    if (code_len <= 0) {
        return env->NewObjectArray(0, str_class, nullptr);
    }

    std::vector<uint8_t> code_buf(static_cast<size_t>(code_len));
    env->GetByteArrayRegion(j_code, 0, code_len, reinterpret_cast<jbyte *>(code_buf.data()));

    std::vector<std::string> formatted_lines;
    {
        std::lock_guard<std::mutex> lock(g_capstone_pool.mutex);
        csh handle = 0;
        if (!g_capstone_pool.get_handle(arch_id, handle)) {
            return env->NewObjectArray(0, str_class, nullptr);
        }

        cs_insn *insn = nullptr;
        size_t count = cs_disasm(
                handle,
                code_buf.data(),
                code_buf.size(),
                static_cast<uint64_t>(base_address),
                static_cast<size_t>(max_instructions),
                &insn
        );

        formatted_lines.reserve(count);
        for (size_t i = 0; i < count; ++i) {
            char addr_buf[32];
            snprintf(addr_buf, sizeof(addr_buf), "0x%llx", static_cast<unsigned long long>(insn[i].address));

            std::string bytes_hex = format_bytes_spaced(insn[i].bytes, insn[i].size);
            bool is_branch = false;
            std::string branch_target;
            extract_branch_info(handle, insn[i], arch_id, is_branch, branch_target);

            // Tab-delimited record: addrHex \t bytesHex \t mnemonic \t opStr \t isBranch(1|0) \t branchTarget
            std::string record;
            record.reserve(128);
            record.append(addr_buf).push_back('\t');
            record.append(bytes_hex).push_back('\t');
            record.append(insn[i].mnemonic).push_back('\t');
            record.append(insn[i].op_str).push_back('\t');
            record.push_back(is_branch ? '1' : '0');
            record.push_back('\t');
            record.append(branch_target);
            formatted_lines.push_back(std::move(record));
        }

        if (insn != nullptr) {
            cs_free(insn, count);
        }
    }

    jobjectArray result = env->NewObjectArray(static_cast<jsize>(formatted_lines.size()), str_class, nullptr);
    if (!result) return nullptr;

    for (size_t i = 0; i < formatted_lines.size(); ++i) {
        jstring line_str = env->NewStringUTF(formatted_lines[i].c_str());
        if (line_str) {
            env->SetObjectArrayElement(result, static_cast<jsize>(i), line_str);
            env->DeleteLocalRef(line_str);
        }
    }
    return result;
}

JNIEXPORT jobjectArray JNICALL
Java_ox_fzer0x_snakeloader_decompiler_NativeAsmEngine_nativeAssemble(
        JNIEnv *env,
        jobject /* thiz */,
        jstring j_assembly,
        jlong base_address,
        jint arch_id) {

    jclass str_class = env->FindClass("java/lang/String");
    if (!str_class) return nullptr;

    // Output format: [status("OK"|"ERR"), payload(compactHex|errorMsg), statementCount]
    jobjectArray result = env->NewObjectArray(3, str_class, nullptr);
    if (!result) return nullptr;

    auto set_result = [&](const char *status, const std::string &payload, size_t count) {
        jstring s0 = env->NewStringUTF(status);
        jstring s1 = env->NewStringUTF(payload.c_str());
        std::string count_str = std::to_string(count);
        jstring s2 = env->NewStringUTF(count_str.c_str());
        env->SetObjectArrayElement(result, 0, s0);
        env->SetObjectArrayElement(result, 1, s1);
        env->SetObjectArrayElement(result, 2, s2);
        if (s0) env->DeleteLocalRef(s0);
        if (s1) env->DeleteLocalRef(s1);
        if (s2) env->DeleteLocalRef(s2);
    };

    if (!j_assembly) {
        set_result("ERR", "Assembly input is null", 0);
        return result;
    }

    const char *raw_asm = env->GetStringUTFChars(j_assembly, nullptr);
    if (!raw_asm) {
        set_result("ERR", "Failed to read assembly string", 0);
        return result;
    }
    std::string asm_code(raw_asm);
    env->ReleaseStringUTFChars(j_assembly, raw_asm);

    std::lock_guard<std::mutex> lock(g_keystone_pool.mutex);
    ks_engine *ks = nullptr;
    if (!g_keystone_pool.get_handle(arch_id, ks)) {
        set_result("ERR", "Unsupported architecture or Keystone initialization failed", 0);
        return result;
    }

    unsigned char *encode = nullptr;
    size_t encode_size = 0;
    size_t stmt_count = 0;

    int rc = ks_asm(
            ks,
            asm_code.c_str(),
            static_cast<uint64_t>(base_address),
            &encode,
            &encode_size,
            &stmt_count
    );

    if (rc != 0) {
        ks_err err = ks_errno(ks);
        std::string err_msg = ks_strerror(err);
        if (encode != nullptr) ks_free(encode);
        set_result("ERR", err_msg, stmt_count);
        return result;
    }

    std::string compact_hex = (encode != nullptr && encode_size > 0)
            ? format_bytes_compact(encode, encode_size)
            : "";

    if (encode != nullptr) {
        ks_free(encode);
    }

    set_result("OK", compact_hex, stmt_count);
    return result;
}

} // extern "C"
