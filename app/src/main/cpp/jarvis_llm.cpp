// Thin JNI wrapper around llama.cpp for Jarvis.
//
// Design notes
//  * One llama_model, several "sessions" (llama_context + its own KV cache).
//    Jarvis uses a 1024-token session for command routing and a 2048-token
//    session for chat, so each keeps its system prompt cached.
//  * Prefix reuse: each session remembers the tokens currently in its KV cache.
//    A new prompt only evaluates the tokens after the longest common prefix.
//  * Strings cross the JNI boundary as UTF-8 byte arrays (never NewStringUTF),
//    so emoji / multi-byte characters split across tokens are safe.
//  * Grammar-constrained sampling uses a fast path: sample normally, check the
//    chosen token against the grammar, and only run the (slow) full grammar pass
//    over the 150k-token vocabulary when that token is rejected.

#include <jni.h>
#include <android/log.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <climits>
#include <cmath>
#include <cstdint>
#include <string>
#include <vector>

#include "llama.h"

#define TAG "JarvisLLM"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

namespace {

// Status codes returned in stats[0] (mirrored in LlamaBridge.kt).
constexpr int ST_EOG = 0;          // model finished (end of generation)
constexpr int ST_MAX_TOKENS = 1;   // hit max_tokens
constexpr int ST_STOPPED = 2;      // callback asked to stop, or abort()
constexpr int ST_ERR_TOKENIZE = -1;
constexpr int ST_ERR_TOO_LONG = -2;
constexpr int ST_ERR_DECODE = -3;
constexpr int ST_ERR_GRAMMAR = -4;
constexpr int ST_ERR_SESSION = -10;

struct Session {
    llama_model *model = nullptr;  // not owned
    llama_context *ctx = nullptr;
    llama_batch_ext *batch = nullptr;
    std::vector<llama_token> cached;  // tokens currently stored in the KV cache (seq 0)
    int n_ctx = 0;
    int n_batch = 0;
    std::atomic<bool> abort{false};
    // Recurrent / hybrid models (Qwen3.5, LFM2) can't truncate their state, so instead we keep a
    // snapshot of the state right after the stable prompt prefix (system prompt) and restore it.
    bool snapshot_mode = false;
    std::vector<uint8_t> snap;
    std::vector<llama_token> snap_tokens;
};

bool starts_with(const std::vector<llama_token> &a, const std::vector<llama_token> &prefix) {
    return prefix.size() <= a.size() && std::equal(prefix.begin(), prefix.end(), a.begin());
}

double now_ms() {
    using namespace std::chrono;
    return duration<double, std::milli>(steady_clock::now().time_since_epoch()).count();
}

void log_callback(enum ggml_log_level level, const char *text, void * /*user*/) {
    int prio = ANDROID_LOG_DEBUG;
    if (level == GGML_LOG_LEVEL_ERROR) prio = ANDROID_LOG_ERROR;
    else if (level == GGML_LOG_LEVEL_WARN) prio = ANDROID_LOG_WARN;
    else if (level == GGML_LOG_LEVEL_INFO) prio = ANDROID_LOG_INFO;
    __android_log_print(prio, "llama", "%s", text);
}

bool abort_callback(void *data) {
    auto *s = static_cast<Session *>(data);
    return s != nullptr && s->abort.load();
}

std::string bytes_to_string(JNIEnv *env, jbyteArray arr) {
    if (arr == nullptr) return {};
    const jsize n = env->GetArrayLength(arr);
    std::string out(static_cast<size_t>(n), '\0');
    if (n > 0) env->GetByteArrayRegion(arr, 0, n, reinterpret_cast<jbyte *>(&out[0]));
    return out;
}

bool tokenize(const llama_vocab *vocab, const std::string &text, std::vector<llama_token> &out) {
    out.resize(text.size() + 16);
    int32_t n = llama_tokenize(vocab, text.data(), static_cast<int32_t>(text.size()), out.data(),
                               static_cast<int32_t>(out.size()), /*add_special*/ true,
                               /*parse_special*/ true);
    if (n == INT32_MIN) return false;
    if (n < 0) {
        out.resize(static_cast<size_t>(-n));
        n = llama_tokenize(vocab, text.data(), static_cast<int32_t>(text.size()), out.data(),
                           static_cast<int32_t>(out.size()), true, true);
        if (n < 0) return false;
    }
    out.resize(static_cast<size_t>(n));
    return true;
}

std::string token_piece(const llama_vocab *vocab, llama_token id) {
    char buf[256];
    int32_t n = llama_token_to_piece(vocab, id, buf, sizeof(buf), 0, /*special*/ false);
    if (n >= 0) return std::string(buf, static_cast<size_t>(n));
    std::string big(static_cast<size_t>(-n), '\0');
    n = llama_token_to_piece(vocab, id, &big[0], static_cast<int32_t>(big.size()), 0, false);
    if (n < 0) return {};
    big.resize(static_cast<size_t>(n));
    return big;
}

// Evaluate tokens[from, to) at their own positions; logits only for the very last one.
int decode_range(Session *s, const std::vector<llama_token> &tokens, size_t from, size_t to,
                 bool want_last_logits) {
    for (size_t i = from; i < to; i += static_cast<size_t>(s->n_batch)) {
        const size_t end = std::min(to, i + static_cast<size_t>(s->n_batch));
        llama_batch_ext_clear(s->batch);
        for (size_t j = i; j < end; ++j) {
            const int32_t idx = llama_batch_ext_add_token(s->batch, 0, tokens[j]);
            if (idx < 0) {
                LOGE("batch add failed: %d", idx);
                return -1;
            }
            const llama_pos pos = static_cast<llama_pos>(j);
            llama_batch_ext_set_pos(s->batch, idx, &pos);
        }
        if (want_last_logits && end == to) {
            llama_batch_ext_set_output_logits(s->batch, static_cast<int32_t>(end - i - 1), true);
        }
        const int32_t rc = llama_process(s->ctx, LLAMA_PROCESS_TYPE_DECODE, s->batch);
        if (rc != 0) {
            LOGE("llama_process failed: %d", rc);
            return rc;
        }
        s->cached.insert(s->cached.end(), tokens.begin() + static_cast<long>(i),
                         tokens.begin() + static_cast<long>(end));
    }
    return 0;
}

jdoubleArray make_stats(JNIEnv *env, const double *stats) {
    jdoubleArray arr = env->NewDoubleArray(6);
    env->SetDoubleArrayRegion(arr, 0, 6, stats);
    return arr;
}

}  // namespace

extern "C" {

JNIEXPORT void JNICALL
Java_com_jarvis_assistant_llm_LlamaBridge_nativeBackendInit(JNIEnv *, jobject) {
    llama_log_set(log_callback, nullptr);
    llama_backend_init();
    LOGI("llama backend initialised: %s", llama_print_system_info());
}

JNIEXPORT jstring JNICALL
Java_com_jarvis_assistant_llm_LlamaBridge_nativeSystemInfo(JNIEnv *env, jobject) {
    return env->NewStringUTF(llama_print_system_info());
}

JNIEXPORT jlong JNICALL
Java_com_jarvis_assistant_llm_LlamaBridge_nativeLoadModel(JNIEnv *env, jobject, jbyteArray jpath) {
    const std::string path = bytes_to_string(env, jpath);
    llama_model_params mp = llama_model_default_params();
    mp.n_gpu_layers = 0;  // CPU only
    llama_model *model = llama_model_load_from_file(path.c_str(), mp);
    if (model == nullptr) {
        LOGE("failed to load model: %s", path.c_str());
        return 0;
    }
    return reinterpret_cast<jlong>(model);
}

JNIEXPORT void JNICALL
Java_com_jarvis_assistant_llm_LlamaBridge_nativeFreeModel(JNIEnv *, jobject, jlong handle) {
    auto *model = reinterpret_cast<llama_model *>(handle);
    if (model != nullptr) llama_model_free(model);
}

JNIEXPORT jlong JNICALL
Java_com_jarvis_assistant_llm_LlamaBridge_nativeNewSession(JNIEnv *, jobject, jlong model_handle,
                                                           jint n_ctx, jint n_batch,
                                                           jint n_threads) {
    auto *model = reinterpret_cast<llama_model *>(model_handle);
    if (model == nullptr) return 0;

    auto *s = new Session();
    s->model = model;

    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = static_cast<uint32_t>(n_ctx);
    cp.n_batch = static_cast<uint32_t>(n_batch);
    cp.n_ubatch = static_cast<uint32_t>(n_batch);
    cp.n_seq_max = 1;
    // We only ever read logits of the last prompt token / generated token.
    // Keeping this at 1 avoids reserving n_batch * n_vocab floats (~300 MB).
    cp.n_outputs_max = 1;
    cp.n_threads = n_threads;
    cp.n_threads_batch = n_threads;
    cp.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_AUTO;
    cp.no_perf = true;
    cp.abort_callback = abort_callback;
    cp.abort_callback_data = s;

    s->ctx = llama_init_from_model(model, cp);
    if (s->ctx == nullptr) {
        LOGE("failed to create context n_ctx=%d", n_ctx);
        delete s;
        return 0;
    }
    s->n_ctx = static_cast<int>(llama_n_ctx(s->ctx));
    s->n_batch = static_cast<int>(llama_n_batch(s->ctx));
    s->snapshot_mode = llama_model_is_recurrent(model) || llama_model_is_hybrid(model);
    s->batch = llama_batch_ext_init(s->ctx);
    if (s->batch == nullptr) {
        llama_free(s->ctx);
        delete s;
        return 0;
    }
    LOGI("session created: n_ctx=%d n_batch=%d threads=%d snapshot_mode=%d", s->n_ctx, s->n_batch, n_threads,
         s->snapshot_mode ? 1 : 0);
    return reinterpret_cast<jlong>(s);
}

JNIEXPORT void JNICALL
Java_com_jarvis_assistant_llm_LlamaBridge_nativeFreeSession(JNIEnv *, jobject, jlong handle) {
    auto *s = reinterpret_cast<Session *>(handle);
    if (s == nullptr) return;
    if (s->batch != nullptr) llama_batch_ext_free(s->batch);
    if (s->ctx != nullptr) llama_free(s->ctx);
    delete s;
}

JNIEXPORT void JNICALL
Java_com_jarvis_assistant_llm_LlamaBridge_nativeSetThreads(JNIEnv *, jobject, jlong handle,
                                                           jint n_threads) {
    auto *s = reinterpret_cast<Session *>(handle);
    if (s != nullptr && s->ctx != nullptr) llama_set_n_threads(s->ctx, n_threads, n_threads);
}

JNIEXPORT void JNICALL
Java_com_jarvis_assistant_llm_LlamaBridge_nativeAbort(JNIEnv *, jobject, jlong handle) {
    auto *s = reinterpret_cast<Session *>(handle);
    if (s != nullptr) s->abort.store(true);
}

JNIEXPORT void JNICALL
Java_com_jarvis_assistant_llm_LlamaBridge_nativeResetCache(JNIEnv *, jobject, jlong handle) {
    auto *s = reinterpret_cast<Session *>(handle);
    if (s == nullptr || s->ctx == nullptr) return;
    llama_memory_clear(llama_get_memory(s->ctx), true);
    s->cached.clear();
}

// "architecture\nflags\nchat_template" as UTF-8 bytes. flags: "hybrid", "recurrent" or "".
JNIEXPORT jbyteArray JNICALL
Java_com_jarvis_assistant_llm_LlamaBridge_nativeModelInfo(JNIEnv *env, jobject, jlong model_handle) {
    auto *model = reinterpret_cast<llama_model *>(model_handle);
    std::string out;
    if (model != nullptr) {
        char arch[128] = {0};
        if (llama_model_meta_val_str(model, "general.architecture", arch, sizeof(arch)) < 0) arch[0] = 0;
        out += arch;
        out += '\n';
        out += llama_model_is_hybrid(model) ? "hybrid" : (llama_model_is_recurrent(model) ? "recurrent" : "");
        out += '\n';
        const char *tmpl = llama_model_chat_template(model, nullptr);
        if (tmpl != nullptr) out += tmpl;
    }
    jbyteArray arr = env->NewByteArray(static_cast<jsize>(out.size()));
    if (!out.empty()) {
        env->SetByteArrayRegion(arr, 0, static_cast<jsize>(out.size()), reinterpret_cast<const jbyte *>(out.data()));
    }
    return arr;
}

JNIEXPORT jint JNICALL
Java_com_jarvis_assistant_llm_LlamaBridge_nativeCountTokens(JNIEnv *env, jobject, jlong model_handle,
                                                            jbyteArray jtext) {
    auto *model = reinterpret_cast<llama_model *>(model_handle);
    if (model == nullptr) return -1;
    std::vector<llama_token> toks;
    if (!tokenize(llama_model_get_vocab(model), bytes_to_string(env, jtext), toks)) return -1;
    return static_cast<jint>(toks.size());
}

// Returns stats: [status, n_prompt, n_prompt_evaluated, prompt_ms, n_generated, gen_ms]
// prefix_len: byte length of the stable start of the prompt (system prompt); used to snapshot
// the state of hybrid/recurrent models so it can be restored instead of re-evaluated.
JNIEXPORT jdoubleArray JNICALL
Java_com_jarvis_assistant_llm_LlamaBridge_nativeGenerate(
        JNIEnv *env, jobject, jlong handle, jbyteArray jprompt, jbyteArray jgrammar, jint prefix_len,
        jint max_tokens, jfloat temperature, jint top_k, jfloat top_p, jfloat repeat_penalty,
        jint seed, jobject callback) {
    double stats[6] = {0, 0, 0, 0, 0, 0};
    auto *s = reinterpret_cast<Session *>(handle);
    if (s == nullptr || s->ctx == nullptr) {
        stats[0] = ST_ERR_SESSION;
        return make_stats(env, stats);
    }
    s->abort.store(false);

    const llama_vocab *vocab = llama_model_get_vocab(s->model);
    const int n_vocab = llama_vocab_n_tokens(vocab);

    const std::string prompt = bytes_to_string(env, jprompt);
    std::vector<llama_token> tokens;
    if (!tokenize(vocab, prompt, tokens) || tokens.empty()) {
        stats[0] = ST_ERR_TOKENIZE;
        return make_stats(env, stats);
    }
    const int n_prompt = static_cast<int>(tokens.size());
    stats[1] = n_prompt;
    if (n_prompt + 8 > s->n_ctx) {
        stats[0] = ST_ERR_TOO_LONG;
        return make_stats(env, stats);
    }
    const int budget = std::max(0, std::min<int>(max_tokens, s->n_ctx - n_prompt - 1));

    // Tokens of the stable prefix (system prompt), for state snapshots of hybrid models.
    std::vector<llama_token> prefix_tokens;
    if (s->snapshot_mode && prefix_len > 0 && static_cast<size_t>(prefix_len) < prompt.size()) {
        std::vector<llama_token> pt;
        if (tokenize(vocab, prompt.substr(0, static_cast<size_t>(prefix_len)), pt) && !pt.empty() &&
            pt.size() < tokens.size() && starts_with(tokens, pt)) {
            prefix_tokens = std::move(pt);
        }
    }

    // ---- prefix reuse ----
    llama_memory_t mem = llama_get_memory(s->ctx);
    size_t lcp = 0;
    while (lcp < s->cached.size() && lcp < tokens.size() && s->cached[lcp] == tokens[lcp]) ++lcp;
    if (lcp >= tokens.size()) lcp = tokens.size() - 1;  // always re-evaluate the last token for logits
    bool reused = false;
    if (lcp == s->cached.size()) {
        reused = true;  // the new prompt only appends to what is already cached
    } else if (lcp > 0 && llama_memory_seq_rm(mem, 0, static_cast<llama_pos>(lcp), -1)) {
        reused = true;  // KV cache truncated (regular transformer)
    }
    if (!reused) {
        // Recurrent/hybrid state can't be truncated: start over, from the prefix snapshot if possible.
        llama_memory_clear(mem, true);
        lcp = 0;
        if (!s->snap.empty() && s->snap_tokens.size() < tokens.size() && starts_with(tokens, s->snap_tokens)) {
            if (llama_state_seq_set_data(s->ctx, s->snap.data(), s->snap.size(), 0) > 0) {
                lcp = s->snap_tokens.size();
            } else {
                llama_memory_clear(mem, true);
            }
        }
    }
    s->cached.assign(tokens.begin(), tokens.begin() + static_cast<long>(lcp));

    const double t0 = now_ms();
    int rc = 0;
    size_t from = lcp;
    if (!prefix_tokens.empty() && from < prefix_tokens.size()) {
        // Evaluate up to the end of the prefix first and snapshot the state there.
        rc = decode_range(s, tokens, from, prefix_tokens.size(), false);
        if (rc == 0) {
            const size_t n = llama_state_seq_get_size(s->ctx, 0);
            s->snap.resize(n);
            if (n > 0 && llama_state_seq_get_data(s->ctx, s->snap.data(), n, 0) == n) {
                s->snap_tokens = prefix_tokens;
                LOGI("saved prompt-prefix state: %zu tokens, %zu KB", prefix_tokens.size(), n / 1024);
            } else {
                s->snap.clear();
                s->snap_tokens.clear();
            }
            from = prefix_tokens.size();
        }
    }
    if (rc == 0) rc = decode_range(s, tokens, from, tokens.size(), true);
    const double t1 = now_ms();
    stats[2] = static_cast<double>(tokens.size() - lcp);
    stats[3] = t1 - t0;
    if (rc != 0) {
        llama_memory_clear(mem, true);
        s->cached.clear();
        stats[0] = (rc == 2 || s->abort.load()) ? ST_STOPPED : ST_ERR_DECODE;
        return make_stats(env, stats);
    }

    // ---- samplers ----
    llama_sampler *grammar = nullptr;
    if (jgrammar != nullptr) {
        const std::string g = bytes_to_string(env, jgrammar);
        grammar = llama_sampler_init_grammar(vocab, g.c_str(), "root");
        if (grammar == nullptr) {
            LOGE("grammar failed to parse");
            stats[0] = ST_ERR_GRAMMAR;
            return make_stats(env, stats);
        }
    }
    llama_sampler_chain_params scp = llama_sampler_chain_default_params();
    scp.no_perf = true;
    llama_sampler *chain = llama_sampler_chain_init(scp);
    if (temperature <= 0.0f) {
        llama_sampler_chain_add(chain, llama_sampler_init_greedy());
    } else {
        if (top_k > 0) llama_sampler_chain_add(chain, llama_sampler_init_top_k(top_k));
        if (repeat_penalty > 1.0f) {
            llama_sampler_chain_add(chain, llama_sampler_init_penalties(n_vocab, 64, repeat_penalty, 0.0f, 0.0f));
        }
        if (top_p > 0.0f && top_p < 1.0f) llama_sampler_chain_add(chain, llama_sampler_init_top_p(top_p, 1));
        llama_sampler_chain_add(chain, llama_sampler_init_temp(temperature));
        llama_sampler_chain_add(chain, llama_sampler_init_dist(
                seed < 0 ? LLAMA_DEFAULT_SEED : static_cast<uint32_t>(seed)));
    }

    jclass cb_class = env->GetObjectClass(callback);
    jmethodID on_token = env->GetMethodID(cb_class, "onToken", "([B)Z");
    if (on_token == nullptr) {
        env->ExceptionClear();
        llama_sampler_free(chain);
        if (grammar) llama_sampler_free(grammar);
        stats[0] = ST_ERR_SESSION;
        return make_stats(env, stats);
    }

    std::vector<llama_token_data> cur(static_cast<size_t>(n_vocab));
    auto fill = [&](const float *logits) {
        for (int i = 0; i < n_vocab; ++i) cur[static_cast<size_t>(i)] = {i, logits[i], 0.0f};
    };

    int status = ST_MAX_TOKENS;
    int n_gen = 0;
    llama_pos pos = static_cast<llama_pos>(tokens.size());
    const double t2 = now_ms();

    while (n_gen < budget) {
        if (s->abort.load()) {
            status = ST_STOPPED;
            break;
        }
        const float *logits = llama_get_logits_ith(s->ctx, -1);
        if (logits == nullptr) {
            status = ST_ERR_DECODE;
            break;
        }

        fill(logits);
        llama_token_data_array arr = {cur.data(), cur.size(), -1, false};
        llama_sampler_apply(chain, &arr);
        llama_token id = arr.data[arr.selected].id;

        if (grammar != nullptr) {
            llama_token_data single = {id, 1.0f, 0.0f};
            llama_token_data_array one = {&single, 1, -1, false};
            llama_sampler_apply(grammar, &one);
            if (std::isinf(single.logit) && single.logit < 0) {
                // Rejected: constrain the full distribution, then sample again.
                fill(logits);
                arr = {cur.data(), cur.size(), -1, false};
                llama_sampler_apply(grammar, &arr);
                llama_sampler_apply(chain, &arr);
                id = arr.data[arr.selected].id;
            }
            llama_sampler_accept(grammar, id);
        }
        llama_sampler_accept(chain, id);

        if (llama_vocab_is_eog(vocab, id)) {
            status = ST_EOG;
            break;
        }

        const std::string piece = token_piece(vocab, id);
        ++n_gen;

        jbyteArray jpiece = env->NewByteArray(static_cast<jsize>(piece.size()));
        if (!piece.empty()) {
            env->SetByteArrayRegion(jpiece, 0, static_cast<jsize>(piece.size()),
                                    reinterpret_cast<const jbyte *>(piece.data()));
        }
        const jboolean keep_going = env->CallBooleanMethod(callback, on_token, jpiece);
        env->DeleteLocalRef(jpiece);
        if (env->ExceptionCheck()) {
            env->ExceptionDescribe();
            env->ExceptionClear();
            status = ST_STOPPED;
            break;
        }
        if (!keep_going) {
            status = ST_STOPPED;
            break;
        }
        if (n_gen >= budget) {
            status = ST_MAX_TOKENS;
            break;
        }

        // Feed the sampled token back in to get the next logits.
        llama_batch_ext_clear(s->batch);
        const int32_t idx = llama_batch_ext_add_token(s->batch, 0, id);
        llama_batch_ext_set_pos(s->batch, idx, &pos);
        llama_batch_ext_set_output_logits(s->batch, idx, true);
        rc = llama_process(s->ctx, LLAMA_PROCESS_TYPE_DECODE, s->batch);
        if (rc != 0) {
            status = (rc == 2 || s->abort.load()) ? ST_STOPPED : ST_ERR_DECODE;
            llama_memory_clear(mem, true);
            s->cached.clear();
            break;
        }
        s->cached.push_back(id);
        ++pos;
    }
    const double t3 = now_ms();

    llama_sampler_free(chain);
    if (grammar != nullptr) llama_sampler_free(grammar);

    stats[0] = status;
    stats[4] = n_gen;
    stats[5] = t3 - t2;
    return make_stats(env, stats);
}

}  // extern "C"
