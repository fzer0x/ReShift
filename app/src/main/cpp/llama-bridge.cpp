#include <jni.h>
#include <string>
#include <vector>
#include <fstream>
#include <sstream>
#include <android/log.h>
#include <memory>
#include <cstring>
#include <algorithm>
#include <thread>
#include <mutex>
#include <atomic>
#include <chrono>
#include <random>
#include <cstdint>

#include "llama.h"

#define LOG_TAG "ReshiftLlamaJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

#ifndef RESHIFT_LLAMA_TAG
#define RESHIFT_LLAMA_TAG "b13799"
#endif

struct NativeLlamaSession {
    std::string model_path;
    llama_model* model = nullptr;
    llama_context* ctx = nullptr;
    const llama_vocab* vocab = nullptr;
    llama_batch_ext* batch = nullptr;
    std::vector<llama_token> cached_tokens;

    // Serializes all inference, KV-cache clears, and teardown to prevent races / UAF
    std::mutex mtx;
    // Lock-free monotonic cancellation watermark: any generation with id <= cancelled_gen_id aborts immediately
    std::atomic<int64_t> cancelled_gen_id{0};

    explicit NativeLlamaSession(const std::string& path) : model_path(path) {}

    ~NativeLlamaSession() {
        std::lock_guard<std::mutex> lock(mtx);
        if (batch) {
            llama_batch_ext_free(batch);
            batch = nullptr;
        }
        if (ctx) {
            llama_free(ctx);
            ctx = nullptr;
        }
        if (model) {
            llama_model_free(model);
            model = nullptr;
        }
        vocab = nullptr;
        cached_tokens.clear();
    }

    bool is_cancelled(int64_t gen_id) const {
        return cancelled_gen_id.load(std::memory_order_acquire) >= gen_id;
    }

    void request_cancel(int64_t gen_id) {
        int64_t prev = cancelled_gen_id.load(std::memory_order_relaxed);
        while (gen_id > prev && !cancelled_gen_id.compare_exchange_weak(
                prev, gen_id, std::memory_order_release, std::memory_order_relaxed)) {
        }
    }
};

static std::once_flag g_llama_init_flag;

static void ensure_llama_backend_initialized() {
    std::call_once(g_llama_init_flag, []() {
        llama_backend_init();
        LOGI("llama_backend_init() executed (llama.cpp %s, GBNF grammar sampler enabled).", RESHIFT_LLAMA_TAG);
    });
}

struct CpuThreadConfig {
    int n_threads;
    int n_threads_batch;
};

/**
 * Selects optimal thread counts for mobile big.LITTLE SoCs:
 * - Token generation (memory-bandwidth bound): 4 threads on 8-core SoCs saturates LPDDR4X/LPDDR5
 *   without triggering barrier contention across all 8 cores.
 * - Prompt prefill (compute bound): uses up to (total_cores - 2), clamped to [4, 6],
 *   giving 2.5-3x faster prompt evaluation on 2+6 SoCs (e.g. Snapdragon 765G).
 */
static CpuThreadConfig detect_optimal_threads() {
    int total_cores = std::max(1, static_cast<int>(std::thread::hardware_concurrency()));
    std::vector<long> max_freqs;
    max_freqs.reserve(static_cast<size_t>(total_cores));

    for (int cpu = 0; cpu < total_cores; ++cpu) {
        std::string freq_path = "/sys/devices/system/cpu/cpu" + std::to_string(cpu) + "/cpufreq/cpuinfo_max_freq";
        std::ifstream f(freq_path);
        long freq = 0;
        if (f >> freq && freq > 0) {
            max_freqs.push_back(freq);
        }
    }

    int perf_cores = 0;
    if (max_freqs.size() >= 2) {
        auto [min_it, max_it] = std::minmax_element(max_freqs.begin(), max_freqs.end());
        long min_freq = *min_it;
        long max_freq = *max_it;
        if (max_freq > min_freq) {
            for (long freq : max_freqs) {
                if (freq > min_freq) {
                    perf_cores++;
                }
            }
        }
    }

    int gen_threads = (total_cores >= 6)
            ? std::clamp(std::max(perf_cores, 4), 2, 4)
            : std::clamp(total_cores / 2, 1, 4);

    int batch_threads = (total_cores >= 6)
            ? std::clamp(total_cores - 2, gen_threads, 6)
            : std::max(gen_threads, total_cores);

    LOGI("CPU topology: total=%d, perf_cores=%d -> n_threads=%d (gen), n_threads_batch=%d (prefill)",
         total_cores, perf_cores, gen_threads, batch_threads);
    return {gen_threads, batch_threads};
}

/**
 * Sanitizes UTF-8 byte streams before passing to ART's JNI NewStringUTF().
 * BPE tokenizers frequently emit multi-byte characters split across adjacent tokens;
 * passing an incomplete or invalid UTF-8 sequence to NewStringUTF triggers CheckJNI aborts on Android.
 * Also strips embedded NUL bytes and replaces 4-byte supplementary codepoints if needed.
 */
static std::string sanitize_utf8_for_jni(const std::string& input, bool trim_incomplete_tail) {
    std::string out;
    out.reserve(input.size());

    const size_t len = input.size();
    size_t i = 0;
    while (i < len) {
        const unsigned char c = static_cast<unsigned char>(input[i]);
        if (c == 0x00) {
            i++;
            continue;
        }
        if (c < 0x80) {
            out.push_back(static_cast<char>(c));
            i++;
        } else if ((c & 0xE0) == 0xC0) {
            if (i + 1 >= len) {
                if (trim_incomplete_tail) break;
                i++;
                continue;
            }
            const unsigned char c1 = static_cast<unsigned char>(input[i + 1]);
            if ((c1 & 0xC0) == 0x80 && c >= 0xC2) {
                out.push_back(static_cast<char>(c));
                out.push_back(static_cast<char>(c1));
                i += 2;
            } else {
                i++;
            }
        } else if ((c & 0xF0) == 0xE0) {
            if (i + 2 >= len) {
                if (trim_incomplete_tail) break;
                i++;
                continue;
            }
            const unsigned char c1 = static_cast<unsigned char>(input[i + 1]);
            const unsigned char c2 = static_cast<unsigned char>(input[i + 2]);
            if ((c1 & 0xC0) == 0x80 && (c2 & 0xC0) == 0x80) {
                out.push_back(static_cast<char>(c));
                out.push_back(static_cast<char>(c1));
                out.push_back(static_cast<char>(c2));
                i += 3;
            } else {
                i++;
            }
        } else if ((c & 0xF8) == 0xF0) {
            // 4-byte UTF-8 (emojis etc.): ART NewStringUTF expects Modified UTF-8 (CESU-8)
            // and rejects raw 4-byte UTF-8 under CheckJNI. Skip safely to prevent JNI abort.
            if (i + 3 >= len) {
                if (trim_incomplete_tail) break;
                i++;
                continue;
            }
            const unsigned char c1 = static_cast<unsigned char>(input[i + 1]);
            const unsigned char c2 = static_cast<unsigned char>(input[i + 2]);
            const unsigned char c3 = static_cast<unsigned char>(input[i + 3]);
            if ((c1 & 0xC0) == 0x80 && (c2 & 0xC0) == 0x80 && (c3 & 0xC0) == 0x80) {
                i += 4;
            } else {
                i++;
            }
        } else {
            i++;
        }
    }
    return out;
}

static void safe_call_progress(JNIEnv *env, jobject j_callback, jmethodID cb_method, int tokens, const std::string& text) {
    if (!j_callback || !cb_method) return;
    const std::string safe_text = sanitize_utf8_for_jni(text, true);
    jstring j_str = env->NewStringUTF(safe_text.c_str());
    if (j_str) {
        env->CallVoidMethod(j_callback, cb_method, tokens, j_str);
        env->DeleteLocalRef(j_str);
    }
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
    }
}

static std::string jstring_to_std(JNIEnv *env, jstring jstr) {
    if (!jstr) return {};
    const char *cstr = env->GetStringUTFChars(jstr, nullptr);
    if (!cstr) return {};
    std::string out(cstr);
    env->ReleaseStringUTFChars(jstr, cstr);
    return out;
}

/**
 * Formats system + user messages using the GGUF model's native chat template when supported
 * by llama_chat_apply_template(), falling back cleanly to ChatML (Qwen2.5 / Qwen3 standard).
 */
static std::string format_chat_prompt(
        const llama_model* model,
        const std::string& sys,
        const std::string& user
) {
    const char* tmpl = llama_model_chat_template(model, nullptr);
    if (tmpl && tmpl[0] != '\0') {
        std::vector<llama_chat_message> messages;
        if (!sys.empty()) {
            messages.push_back({"system", sys.c_str()});
        }
        messages.push_back({"user", user.c_str()});

        std::vector<char> buf(std::max<size_t>(2048, (sys.size() + user.size()) * 2 + 256));
        int32_t res = llama_chat_apply_template(
                tmpl,
                messages.data(),
                messages.size(),
                true, // add_ass = true -> appends assistant turn header
                buf.data(),
                static_cast<int32_t>(buf.size())
        );
        if (res > static_cast<int32_t>(buf.size())) {
            buf.resize(static_cast<size_t>(res) + 1);
            res = llama_chat_apply_template(
                    tmpl,
                    messages.data(),
                    messages.size(),
                    true,
                    buf.data(),
                    static_cast<int32_t>(buf.size())
            );
        }
        if (res > 0) {
            std::string formatted(buf.data(), static_cast<size_t>(res));
            // For Qwen3 / thinking-capable templates, close empty <think> block immediately so
            // mobile inference does not burn hundreds of tokens (or conflict with GBNF JSON/JS output).
            const std::string tmpl_str(tmpl);
            if (tmpl_str.find("<think>") != std::string::npos &&
                formatted.find("<think>") == std::string::npos) {
                formatted += "<think>\n\n</think>\n";
            }
            return formatted;
        }
    }

    // Fallback: ChatML (Qwen2.5 / Qwen3 / Hermes / DeepSeek-ChatML)
    std::string full_prompt;
    full_prompt.reserve(sys.size() + user.size() + 96);
    if (!sys.empty()) {
        full_prompt += "<|im_start|>system\n" + sys + "<|im_end|>\n";
    }
    full_prompt += "<|im_start|>user\n" + user + "<|im_end|>\n<|im_start|>assistant\n";
    char arch_buf[64] = {0};
    if (llama_model_meta_val_str(model, "general.architecture", arch_buf, sizeof(arch_buf)) > 0) {
        if (std::string(arch_buf).find("qwen3") != std::string::npos) {
            full_prompt += "<think>\n\n</think>\n";
        }
    }
    return full_prompt;
}

static bool tokenize_string(
        const llama_vocab* vocab,
        const std::string& text,
        bool add_special,
        bool parse_special,
        std::vector<llama_token>& out_tokens
) {
    const int32_t n_max = static_cast<int32_t>(text.length()) + 128;
    out_tokens.resize(static_cast<size_t>(n_max));
    int32_t n = llama_tokenize(
            vocab,
            text.c_str(),
            static_cast<int32_t>(text.length()),
            out_tokens.data(),
            n_max,
            add_special,
            parse_special
    );
    if (n < 0) {
        out_tokens.resize(static_cast<size_t>(-n));
        n = llama_tokenize(
                vocab,
                text.c_str(),
                static_cast<int32_t>(text.length()),
                out_tokens.data(),
                static_cast<int32_t>(out_tokens.size()),
                add_special,
                parse_special
        );
    }
    if (n <= 0) {
        out_tokens.clear();
        return false;
    }
    out_tokens.resize(static_cast<size_t>(n));
    return true;
}

/**
 * Truncates ONLY the user message content when the prompt exceeds max_allowed_prompt_tokens,
 * preserving BOTH the system instruction AND the closing assistant turn header
 * (e.g. `<|im_end|>\n<|im_start|>assistant\n`) so the model never generates mid-prompt!
 * Also preserves the last 25% of the user prompt (which contains the final instructions / directive).
 */
static bool build_budgeted_prompt_tokens(
        const llama_model* model,
        const llama_vocab* vocab,
        const std::string& sys,
        const std::string& user,
        int32_t max_allowed_prompt_tokens,
        std::vector<llama_token>& out_tokens
) {
    std::string formatted = format_chat_prompt(model, sys, user);
    if (!tokenize_string(vocab, formatted, true, true, out_tokens)) {
        return false;
    }
    if (static_cast<int32_t>(out_tokens.size()) <= max_allowed_prompt_tokens) {
        return true;
    }

    LOGW("Prompt tokens (%zu) exceed max allowed context (%d). Shrinking user content while preserving chat template turn headers.",
         out_tokens.size(), max_allowed_prompt_tokens);

    std::string trimmed_user = user;
    constexpr int kMaxShrinkPasses = 4;
    for (int pass = 0; pass < kMaxShrinkPasses && static_cast<int32_t>(out_tokens.size()) > max_allowed_prompt_tokens; ++pass) {
        const double ratio = static_cast<double>(max_allowed_prompt_tokens) / static_cast<double>(out_tokens.size());
        // Apply slight safety margin (0.88) so we converge in 1-2 passes
        const size_t target_chars = std::max<size_t>(
                256,
                static_cast<size_t>(trimmed_user.size() * std::clamp(ratio * 0.88, 0.25, 0.90))
        );
        if (target_chars >= trimmed_user.size()) {
            break;
        }

        // Preserve head (65%: goal + top ranked classes) and tail (30%: final directives / error summary)
        const size_t head_len = (target_chars * 65) / 100;
        const size_t tail_len = (target_chars * 30) / 100;
        const std::string marker = "\n\n[... Context truncated cleanly for on-device window ...]\n\n";

        // Snap head/tail to newline boundaries for clean code/AST cuts
        size_t clean_head = trimmed_user.rfind('\n', head_len);
        if (clean_head == std::string::npos || clean_head < head_len / 2) {
            clean_head = head_len;
        }
        size_t tail_start = (trimmed_user.size() > tail_len) ? (trimmed_user.size() - tail_len) : clean_head;
        size_t clean_tail = trimmed_user.find('\n', tail_start);
        if (clean_tail != std::string::npos && clean_tail + 1 < trimmed_user.size()) {
            tail_start = clean_tail + 1;
        }

        if (tail_start > clean_head + marker.size()) {
            trimmed_user = trimmed_user.substr(0, clean_head) + marker + trimmed_user.substr(tail_start);
        } else {
            trimmed_user = trimmed_user.substr(0, clean_head) + "\n[... Truncated ...]";
        }

        formatted = format_chat_prompt(model, sys, trimmed_user);
        if (!tokenize_string(vocab, formatted, true, true, out_tokens)) {
            return false;
        }
    }

    // Hard fallback: if still over budget (e.g. huge system prompt), keep head + closing assistant header tokens
    if (static_cast<int32_t>(out_tokens.size()) > max_allowed_prompt_tokens) {
        std::vector<llama_token> suffix_tokens;
        const std::string minimal_formatted = format_chat_prompt(model, "", "X");
        const size_t x_pos = minimal_formatted.rfind('X');
        if (x_pos != std::string::npos && x_pos + 1 < minimal_formatted.size()) {
            const std::string suffix_str = minimal_formatted.substr(x_pos + 1);
            tokenize_string(vocab, suffix_str, false, true, suffix_tokens);
        }
        const int32_t keep_head = std::max(64, max_allowed_prompt_tokens - static_cast<int32_t>(suffix_tokens.size()));
        out_tokens.resize(static_cast<size_t>(keep_head));
        out_tokens.insert(out_tokens.end(), suffix_tokens.begin(), suffix_tokens.end());
        LOGW("Applied hard token budget clamp to %zu tokens (preserved %zu assistant header tokens).",
             out_tokens.size(), suffix_tokens.size());
    }

    return !out_tokens.empty();
}

/**
 * Checks if generated output ends with a chat-template stop marker that wasn't caught as EOG.
 * If found, trims the stop marker and returns true.
 */
static bool strip_trailing_stop_sequence(std::string& text) {
    static const char* kStopMarkers[] = {
            "<|im_end|>",
            "<|endoftext|>",
            "<|eot_id|>",
            "<|end_of_text|>",
            "<end_of_turn>",
            "</s>"
    };
    for (const char* marker : kStopMarkers) {
        const size_t mlen = std::strlen(marker);
        if (text.size() >= mlen && text.compare(text.size() - mlen, mlen, marker) == 0) {
            text.erase(text.size() - mlen);
            return true;
        }
    }
    return false;
}

/**
 * Builds a modern llama_sampler_chain with optional GBNF grammar enforcement.
 * Order matters:
 *  1. GBNF grammar (if provided) masks out invalid tokens FIRST so downstream top-k/top-p
 *     never prune away all grammatically valid continuations.
 *  2. Penalties -> Top-K -> Top-P -> Temp -> Dist (or Greedy when temperature <= 0.05).
 */
static llama_sampler* build_sampler_chain(
        const llama_vocab* vocab,
        float temperature,
        const std::string& gbnf_grammar,
        const std::string& grammar_root,
        bool& out_grammar_active
) {
    out_grammar_active = false;
    llama_sampler_chain_params sparams = llama_sampler_chain_default_params();
    sparams.no_perf = true;
    llama_sampler* chain = llama_sampler_chain_init(sparams);

    if (!gbnf_grammar.empty()) {
        const std::string root_rule = grammar_root.empty() ? "root" : grammar_root;
        llama_sampler* grammar_smpl = llama_sampler_init_grammar(vocab, gbnf_grammar.c_str(), root_rule.c_str());
        if (grammar_smpl != nullptr) {
            llama_sampler_chain_add(chain, grammar_smpl);
            out_grammar_active = true;
            LOGI("GBNF grammar sampler attached (root='%s', bytes=%zu)", root_rule.c_str(), gbnf_grammar.size());
        } else {
            LOGW("Failed to compile GBNF grammar (root='%s') — falling back to unconstrained sampling!", root_rule.c_str());
        }
    }

    const int32_t n_vocab = llama_vocab_n_tokens(vocab);
    // Milder repetition penalty under GBNF so repeated JSON keys/punctuation are never distorted
    const float repeat_penalty = out_grammar_active ? 1.03f : 1.08f;
    llama_sampler_chain_add(chain, llama_sampler_init_penalties(n_vocab, 64, repeat_penalty, 0.0f, 0.0f));

    if (temperature <= 0.05f) {
        llama_sampler_chain_add(chain, llama_sampler_init_greedy());
    } else {
        llama_sampler_chain_add(chain, llama_sampler_init_top_k(40));
        llama_sampler_chain_add(chain, llama_sampler_init_top_p(0.92f, 1));
        llama_sampler_chain_add(chain, llama_sampler_init_temp(temperature));
        const uint32_t seed = static_cast<uint32_t>(
                std::chrono::steady_clock::now().time_since_epoch().count() & 0xFFFFFFFFu
        );
        llama_sampler_chain_add(chain, llama_sampler_init_dist(seed));
    }

    return chain;
}

extern "C" {

JNIEXPORT jstring JNICALL
Java_ox_fzer0x_snakeloader_ai_OnDeviceLlmEngine_nativeGetEngineInfo(
        JNIEnv *env,
        jobject /* thiz */
) {
    std::string info = std::string("llama.cpp ") + RESHIFT_LLAMA_TAG + " (GBNF + FlashAttn + Q8_0 KV)";
    return env->NewStringUTF(info.c_str());
}

JNIEXPORT jboolean JNICALL
Java_ox_fzer0x_snakeloader_ai_OnDeviceLlmEngine_nativeSupportsGpuOffload(
        JNIEnv * /* env */,
        jobject /* thiz */
) {
    ensure_llama_backend_initialized();
    return llama_supports_gpu_offload() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jlong JNICALL
Java_ox_fzer0x_snakeloader_ai_OnDeviceLlmEngine_nativeInitModel(
        JNIEnv *env,
        jobject /* thiz */,
        jstring j_model_path,
        jint n_gpu_layers,
        jint requested_ctx,
        jint requested_threads,
        jint requested_threads_batch,
        jint requested_batch,
        jint requested_ubatch,
        jint kv_cache_type,
        jboolean flash_attn,
        jboolean use_mmap,
        jboolean use_mlock
) {
    if (!j_model_path) return 0;

    const std::string path = jstring_to_std(env, j_model_path);
    if (path.empty()) return 0;

    ensure_llama_backend_initialized();

    auto session = std::make_unique<NativeLlamaSession>(path);

    const bool gpu_supported = llama_supports_gpu_offload();
    const int32_t effective_gpu_layers = (gpu_supported && n_gpu_layers > 0)
            ? std::clamp(static_cast<int32_t>(n_gpu_layers), 0, 999)
            : 0;

    llama_model_params model_params = llama_model_default_params();
    model_params.n_gpu_layers = effective_gpu_layers;
    const bool mmap_on = (use_mmap == JNI_TRUE);
    const bool mlock_on = (use_mlock == JNI_TRUE);
    model_params.load_mode = (mmap_on && mlock_on) ? LLAMA_LOAD_MODE_MMAP_MLOCK
            : (mmap_on ? LLAMA_LOAD_MODE_MMAP
                       : (mlock_on ? LLAMA_LOAD_MODE_MLOCK : LLAMA_LOAD_MODE_NONE));

    const char* backend_desc = (effective_gpu_layers > 0)
            ? "GPU Offload"
            : ((n_gpu_layers > 0) ? "CPU ARM NEON+DotProd+Llamafile (GPU offload not compiled in build)" : "CPU ARM NEON+DotProd+Llamafile");
    LOGI("Loading llama.cpp (%s) model from file: %s (Backend: %s, gpu_layers=%d, load_mode=%s)",
         RESHIFT_LLAMA_TAG, path.c_str(), backend_desc, effective_gpu_layers,
         llama_load_mode_name(model_params.load_mode));

    session->model = llama_model_load_from_file(path.c_str(), model_params);
    if (!session->model) {
        LOGE("Failed to load llama.cpp model from %s", path.c_str());
        return 0;
    }

    session->vocab = llama_model_get_vocab(session->model);
    if (!session->vocab) {
        LOGE("Failed to obtain llama_vocab for model %s", path.c_str());
        return 0;
    }

    const int32_t model_train_ctx = llama_model_n_ctx_train(session->model);
    const int32_t desired_ctx = (requested_ctx > 0) ? static_cast<int32_t>(requested_ctx) : 4096;
    const int32_t max_supported_ctx = std::min(16384, model_train_ctx > 0 ? model_train_ctx : 4096);
    const int32_t effective_ctx = std::clamp(desired_ctx, 1024, std::max(1024, max_supported_ctx));

    const int32_t total_cores = std::max(1, static_cast<int32_t>(std::thread::hardware_concurrency()));
    const CpuThreadConfig auto_threads = detect_optimal_threads();
    const int32_t effective_threads = (requested_threads > 0)
            ? std::clamp(static_cast<int32_t>(requested_threads), 1, total_cores)
            : auto_threads.n_threads;
    const int32_t effective_threads_batch = (requested_threads_batch > 0)
            ? std::clamp(static_cast<int32_t>(requested_threads_batch), effective_threads, total_cores)
            : std::max(effective_threads, auto_threads.n_threads_batch);

    const int32_t effective_batch = (requested_batch > 0)
            ? std::clamp(static_cast<int32_t>(requested_batch), 64, std::min(1024, effective_ctx))
            : 256;
    const int32_t effective_ubatch = (requested_ubatch > 0)
            ? std::clamp(static_cast<int32_t>(requested_ubatch), 64, effective_batch)
            : std::min(256, effective_batch);

    ggml_type kv_ggml_type = GGML_TYPE_Q8_0;
    const char* kv_label = "Q8_0";
    if (kv_cache_type == 0) {
        kv_ggml_type = GGML_TYPE_F16;
        kv_label = "F16";
    } else if (kv_cache_type == 2) {
        kv_ggml_type = GGML_TYPE_Q4_0;
        kv_label = "Q4_0";
    }

    // Q4_0 V-cache requires Flash Attention enabled in llama.cpp
    const bool effective_flash_attn = (flash_attn == JNI_TRUE) || (kv_ggml_type == GGML_TYPE_Q4_0);

    llama_context_params ctx_params = llama_context_default_params();
    ctx_params.n_ctx = static_cast<uint32_t>(effective_ctx);
    ctx_params.n_batch = static_cast<uint32_t>(effective_batch);
    ctx_params.n_ubatch = static_cast<uint32_t>(effective_ubatch);
    ctx_params.n_threads = effective_threads;
    ctx_params.n_threads_batch = effective_threads_batch;
    ctx_params.flash_attn_type = effective_flash_attn
            ? LLAMA_FLASH_ATTN_TYPE_ENABLED
            : LLAMA_FLASH_ATTN_TYPE_DISABLED;
    ctx_params.type_k = kv_ggml_type;
    ctx_params.type_v = kv_ggml_type;
    ctx_params.no_perf = true;

    session->ctx = llama_init_from_model(session->model, ctx_params);
    if (!session->ctx) {
        LOGE("Failed to create llama.cpp context for model %s (n_ctx=%d, batch=%d, kv=%s)",
             path.c_str(), effective_ctx, effective_batch, kv_label);
        return 0;
    }

    session->batch = llama_batch_ext_init(session->ctx);
    if (!session->batch) {
        LOGE("Failed to allocate llama_batch_ext for model %s", path.c_str());
        return 0;
    }

    LOGI("llama.cpp (%s) initialized: vocab=%d, n_ctx=%d (train=%d), threads=%d/%d, batch=%d/%d, KV=%s, FlashAttn=%s, gpu_layers=%d | ptr=%p",
         RESHIFT_LLAMA_TAG, llama_vocab_n_tokens(session->vocab), effective_ctx, model_train_ctx,
         effective_threads, effective_threads_batch, effective_batch, effective_ubatch,
         kv_label, effective_flash_attn ? "ON" : "OFF", effective_gpu_layers, session.get());
    return reinterpret_cast<jlong>(session.release());
}

JNIEXPORT void JNICALL
Java_ox_fzer0x_snakeloader_ai_OnDeviceLlmEngine_nativeCancelGeneration(
        JNIEnv * /* env */,
        jobject /* thiz */,
        jlong context_ptr,
        jlong generation_id
) {
    if (context_ptr == 0) return;
    auto *session = reinterpret_cast<NativeLlamaSession *>(context_ptr);
    const int64_t target_id = (generation_id > 0) ? static_cast<int64_t>(generation_id) : INT64_MAX;
    session->request_cancel(target_id);
    LOGI("Native cancellation requested up to generation_id=%lld", static_cast<long long>(target_id));
}

JNIEXPORT void JNICALL
Java_ox_fzer0x_snakeloader_ai_OnDeviceLlmEngine_nativeClearKvCache(
        JNIEnv * /* env */,
        jobject /* thiz */,
        jlong context_ptr
) {
    if (context_ptr == 0) return;
    auto *session = reinterpret_cast<NativeLlamaSession *>(context_ptr);
    std::lock_guard<std::mutex> lock(session->mtx);
    if (session->ctx) {
        llama_memory_t mem = llama_get_memory(session->ctx);
        if (mem) {
            llama_memory_clear(mem, true);
        }
    }
    session->cached_tokens.clear();
    LOGI("Native KV-cache & cached_tokens cleared cleanly.");
}

JNIEXPORT jstring JNICALL
Java_ox_fzer0x_snakeloader_ai_OnDeviceLlmEngine_nativeGenerate(
        JNIEnv *env,
        jobject /* thiz */,
        jlong context_ptr,
        jlong generation_id,
        jboolean clear_cache,
        jstring j_prompt,
        jstring j_system_instruction,
        jint max_tokens,
        jfloat temperature,
        jstring j_gbnf_grammar,
        jstring j_grammar_root,
        jobject j_callback
) {
    if (context_ptr == 0) {
        jclass exClass = env->FindClass("java/lang/IllegalArgumentException");
        env->ThrowNew(exClass, "NativeLlamaSession pointer is null");
        return nullptr;
    }

    auto *session = reinterpret_cast<NativeLlamaSession *>(context_ptr);
    const int64_t gen_id = static_cast<int64_t>(generation_id);

    // Serialize all inference on this session so a new run can NEVER race with an aborting run
    std::lock_guard<std::mutex> lock(session->mtx);

    if (!session->model || !session->ctx || !session->vocab || !session->batch) {
        jclass exClass = env->FindClass("java/lang/IllegalStateException");
        env->ThrowNew(exClass, "NativeLlamaSession is invalid or model uninitialized");
        return nullptr;
    }

    if (session->is_cancelled(gen_id)) {
        LOGI("Generation #%lld was cancelled before prefill started.", static_cast<long long>(gen_id));
        return nullptr;
    }

    jmethodID cb_method = nullptr;
    if (j_callback) {
        jclass cb_class = env->GetObjectClass(j_callback);
        if (cb_class) {
            cb_method = env->GetMethodID(cb_class, "onProgress", "(ILjava/lang/String;)V");
            if (env->ExceptionCheck()) {
                LOGW("onProgress JNI method lookup failed (check ProGuard rules) — continuing without progress callbacks");
                env->ExceptionClear();
                cb_method = nullptr;
            }
            env->DeleteLocalRef(cb_class);
        }
    }

    const std::string prompt = jstring_to_std(env, j_prompt);
    const std::string sys = jstring_to_std(env, j_system_instruction);
    const std::string gbnf_grammar = jstring_to_std(env, j_gbnf_grammar);
    const std::string grammar_root = jstring_to_std(env, j_grammar_root);

    // Compute balanced context window budget so prompt ALWAYS preserves assistant turn header
    const int32_t ctx_size = static_cast<int32_t>(llama_n_ctx(session->ctx));
    const int32_t requested_max = (max_tokens > 0) ? static_cast<int32_t>(max_tokens) : 2048;
    const int32_t effective_max_tokens = std::clamp(requested_max, 256, std::min(2048, ctx_size / 2));
    const int32_t max_allowed_prompt_tokens = std::max(512, ctx_size - effective_max_tokens - 32);

    safe_call_progress(env, j_callback, cb_method, -1,
                       "Tokenizing prompt (" + std::to_string(prompt.size() + sys.size()) + " chars)...");

    std::vector<llama_token> tokens;
    if (!build_budgeted_prompt_tokens(
            session->model,
            session->vocab,
            sys,
            prompt,
            max_allowed_prompt_tokens,
            tokens)) {
        LOGE("Failed to tokenize prompt");
        return env->NewStringUTF("// Error: Tokenization failed in llama.cpp");
    }

    const int32_t n_tokens = static_cast<int32_t>(tokens.size());

    // Deterministic KV-Cache management:
    // - On clear_cache == true (new agent run / after abort / explicit reset): wipe KV cache 100%
    // - On clear_cache == false (multi-round tool continuation within the SAME run): safely reuse
    //   ONLY the shared prompt prefix (never stale generated tokens).
    llama_memory_t mem = llama_get_memory(session->ctx);
    int32_t common_prefix = 0;

    if (clear_cache == JNI_TRUE) {
        llama_memory_clear(mem, true);
        session->cached_tokens.clear();
        LOGI("Generation #%lld: Full KV-cache reset (fresh run).", static_cast<long long>(gen_id));
    } else if (!session->cached_tokens.empty()) {
        const int32_t max_common = std::min(static_cast<int32_t>(session->cached_tokens.size()), n_tokens - 1);
        while (common_prefix < max_common &&
               session->cached_tokens[static_cast<size_t>(common_prefix)] == tokens[static_cast<size_t>(common_prefix)]) {
            common_prefix++;
        }

        if (common_prefix > 0) {
            if (!llama_memory_seq_rm(mem, 0, static_cast<llama_pos>(common_prefix), -1)) {
                LOGW("llama_memory_seq_rm failed at pos %d; clearing full KV memory", common_prefix);
                llama_memory_clear(mem, true);
                session->cached_tokens.clear();
                common_prefix = 0;
            }
        } else {
            llama_memory_clear(mem, true);
            session->cached_tokens.clear();
        }
    } else {
        llama_memory_clear(mem, true);
    }

    const auto prefill_start = std::chrono::steady_clock::now();
    const int32_t tokens_to_eval = n_tokens - common_prefix;
    LOGI("Generation #%lld prefill: total=%d tokens, KV-cached=%d, eval=%d, max_gen=%d (n_ctx=%d)",
         static_cast<long long>(gen_id), n_tokens, common_prefix, tokens_to_eval, effective_max_tokens, ctx_size);

    safe_call_progress(env, j_callback, cb_method, -1,
                       "Prefill starting: 0/" + std::to_string(tokens_to_eval) + " tokens" +
                       (common_prefix > 0 ? " (" + std::to_string(common_prefix) + " KV-cached)" : " (fresh KV)") +
                       " [ctx=" + std::to_string(ctx_size) + "]...");

    // Chunked Batch Decoding Loop with cancellation check & live telemetry on every chunk
    const int32_t n_batch = static_cast<int32_t>(llama_n_batch(session->ctx));
    for (int32_t i = common_prefix; i < n_tokens; i += n_batch) {
        if (session->is_cancelled(gen_id)) {
            LOGI("Generation #%lld cancelled during prompt prefill at chunk %d/%d — clearing KV cache.",
                 static_cast<long long>(gen_id), i, n_tokens);
            llama_memory_clear(mem, true);
            session->cached_tokens.clear();
            return nullptr;
        }

        const int32_t n_eval = std::min(n_batch, n_tokens - i);
        llama_batch_ext_clear(session->batch);

        for (int32_t j = 0; j < n_eval; ++j) {
            const int32_t idx = llama_batch_ext_add_token(session->batch, 0, tokens[static_cast<size_t>(i + j)]);
            if (idx < 0) {
                LOGE("llama_batch_ext_add_token failed at chunk pos %d (err=%d)", i + j, idx);
                session->cached_tokens.clear();
                llama_memory_clear(mem, true);
                return env->NewStringUTF("// Error: Prompt batch build failed in llama.cpp");
            }
            const llama_pos pos = static_cast<llama_pos>(i + j);
            llama_batch_ext_set_pos(session->batch, idx, &pos);
            const bool is_last_prompt_token = (i + j == n_tokens - 1);
            llama_batch_ext_set_output_logits(session->batch, idx, is_last_prompt_token);
        }

        if (llama_process(session->ctx, LLAMA_PROCESS_TYPE_DECODE, session->batch) != 0) {
            LOGE("llama_process(DECODE) failed at batch chunk position %d", i);
            session->cached_tokens.clear();
            llama_memory_clear(mem, true);
            return env->NewStringUTF("// Error: Prompt chunk decoding failed in llama.cpp");
        }

        if (j_callback && cb_method && !session->is_cancelled(gen_id)) {
            const int32_t evaluated_so_far = (i + n_eval) - common_prefix;
            const int pct = (tokens_to_eval > 0) ? static_cast<int>((evaluated_so_far * 100LL) / tokens_to_eval) : 100;
            const double elapsed = std::chrono::duration<double>(std::chrono::steady_clock::now() - prefill_start).count();
            const double live_tps = (elapsed > 0.01) ? (evaluated_so_far / elapsed) : 0.0;
            char msg_buf[192];
            std::snprintf(msg_buf, sizeof(msg_buf),
                          "Prefill %d/%d tokens (%d%%, %.1f tok/s)...",
                          evaluated_so_far, tokens_to_eval, pct, live_tps);
            safe_call_progress(env, j_callback, cb_method, -1, msg_buf);
        }
    }

    const auto prefill_end = std::chrono::steady_clock::now();
    const double prefill_sec = std::chrono::duration<double>(prefill_end - prefill_start).count();
    const double prefill_tps = (prefill_sec > 0.001) ? (tokens_to_eval / prefill_sec) : 0.0;

    // Cache ONLY the clean prompt tokens (never partial generated script tokens)
    session->cached_tokens = tokens;

    if (j_callback && cb_method && !session->is_cancelled(gen_id)) {
        char msg_buf[224];
        std::snprintf(msg_buf, sizeof(msg_buf),
                      "Prefill done (%d tok in %.1fs, %.1f tok/s). %s",
                      tokens_to_eval, prefill_sec, prefill_tps,
                      !gbnf_grammar.empty() ? "Compiling GBNF grammar & sampling first token..." : "Sampling first token...");
        safe_call_progress(env, j_callback, cb_method, -1, msg_buf);
    }

    // Build Sampler Chain (with optional GBNF grammar enforcement)
    bool grammar_active = false;
    llama_sampler* sampler = build_sampler_chain(
            session->vocab,
            temperature,
            gbnf_grammar,
            grammar_root,
            grammar_active
    );

    std::string generated_result;
    generated_result.reserve(4096);
    int32_t cur_generated = 0;
    bool was_cancelled = false;

    const auto gen_start = std::chrono::steady_clock::now();
    auto last_ui_notify = gen_start;

    while (cur_generated < effective_max_tokens) {
        if (session->is_cancelled(gen_id)) {
            was_cancelled = true;
            LOGI("Generation #%lld cancelled during decode at token %d — wiping KV cache.",
                 static_cast<long long>(gen_id), cur_generated);
            break;
        }

        const llama_token new_token = llama_sampler_sample(sampler, session->ctx, -1);

        if (llama_vocab_is_eog(session->vocab, new_token)) {
            LOGI("EOG token reached after %d tokens (grammar_active=%d)", cur_generated, grammar_active ? 1 : 0);
            break;
        }

        char piece_buf[256];
        const int32_t n_chars = llama_token_to_piece(session->vocab, new_token, piece_buf, sizeof(piece_buf), 0, true);
        if (n_chars > 0) {
            generated_result.append(piece_buf, static_cast<size_t>(n_chars));
        } else if (n_chars < 0) {
            std::string dynamic_buf(static_cast<size_t>(-n_chars), '\0');
            const int32_t n_chars2 = llama_token_to_piece(session->vocab, new_token, dynamic_buf.data(), -n_chars, 0, true);
            if (n_chars2 > 0) {
                generated_result.append(dynamic_buf.data(), static_cast<size_t>(n_chars2));
            }
        }

        // Guard against text-level chat template stop markers leaking into output
        if (strip_trailing_stop_sequence(generated_result)) {
            LOGI("Stop sequence detected in text stream after %d tokens.", cur_generated + 1);
            break;
        }

        const llama_pos next_pos = static_cast<llama_pos>(n_tokens + cur_generated);
        cur_generated++;

        // Time-throttled JNI progress callback (every 150ms) — skip if already cancelled
        if (j_callback && cb_method && !session->is_cancelled(gen_id)) {
            const auto now = std::chrono::steady_clock::now();
            if (cur_generated == 1 || std::chrono::duration_cast<std::chrono::milliseconds>(now - last_ui_notify).count() >= 150) {
                last_ui_notify = now;
                safe_call_progress(env, j_callback, cb_method, cur_generated, generated_result);
            }
        }

        if (next_pos + 1 >= ctx_size) {
            LOGW("Context window limit (%d) reached at generated token %d", ctx_size, cur_generated);
            break;
        }

        llama_batch_ext_clear(session->batch);
        const int32_t idx = llama_batch_ext_add_token(session->batch, 0, new_token);
        llama_batch_ext_set_pos(session->batch, idx, &next_pos);
        llama_batch_ext_set_output_logits(session->batch, idx, true);

        if (llama_process(session->ctx, LLAMA_PROCESS_TYPE_DECODE, session->batch) != 0) {
            LOGE("llama_process(DECODE) failed during token generation step %d", cur_generated);
            llama_memory_clear(mem, true);
            session->cached_tokens.clear();
            break;
        }
    }

    llama_sampler_free(sampler);

    if (was_cancelled) {
        // Never leave partial/aborted KV states in memory
        llama_memory_clear(mem, true);
        session->cached_tokens.clear();
        return nullptr;
    }

    const auto gen_end = std::chrono::steady_clock::now();
    const double gen_sec = std::chrono::duration<double>(gen_end - gen_start).count();
    const double gen_tps = (gen_sec > 0.001) ? (cur_generated / gen_sec) : 0.0;

    if (j_callback && cb_method && !session->is_cancelled(gen_id)) {
        safe_call_progress(env, j_callback, cb_method, cur_generated, generated_result);
    }

    LOGI("Generation #%lld complete! Prefill: %.1f tok/s (%d eval, %d cached) | Decode: %.1f tok/s (%d tokens, %.2fs, GBNF=%s)",
         static_cast<long long>(gen_id), prefill_tps, tokens_to_eval, common_prefix, gen_tps, cur_generated, gen_sec, grammar_active ? "ON" : "OFF");

    const std::string safe_final = sanitize_utf8_for_jni(generated_result, false);
    return env->NewStringUTF(safe_final.c_str());
}

JNIEXPORT void JNICALL
Java_ox_fzer0x_snakeloader_ai_OnDeviceLlmEngine_nativeFreeModel(
        JNIEnv * /* env */,
        jobject /* thiz */,
        jlong context_ptr
) {
    if (context_ptr != 0) {
        auto *session = reinterpret_cast<NativeLlamaSession *>(context_ptr);
        // Cancel any in-flight generation first so ~NativeLlamaSession() can acquire mtx cleanly
        session->request_cancel(INT64_MAX);
        LOGI("Freeing NativeLlamaSession at address: %p", session);
        delete session;
    }
}

} // extern "C"
