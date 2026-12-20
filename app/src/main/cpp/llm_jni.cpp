// JNI bridge between the app (app.localllm.engine.LlamaNative) and llama.cpp.
// Based on llama.cpp examples/llama.android (MIT), adapted for:
//  - configurable context size, threads, temperature
//  - "lite mode" for low-RAM phones: lazy tensor reads from storage, no weight
//    repacking (keeps weights in the page cache only), quantized KV cache
//  - explicit end-of-turn so a cancelled reply still enters the chat history
#include <android/log.h>
#include <jni.h>

#include <algorithm>
#include <cmath>
#include <iomanip>
#include <sstream>
#include <cstdint>
#include <cstdlib>
#if defined(__linux__)
#include <sys/auxv.h>
#endif
#include <string>
#include <vector>

#include "chat.h"
#include "common.h"
#include "llama.h"
#include "sampling.h"

#define LOG_TAG "localllm"
#include "logging.h"  // after llama.h: needs ggml_log_level

namespace {

constexpr int OVERFLOW_HEADROOM = 4;
constexpr int BATCH_SIZE = 256;

llama_model *g_model = nullptr;
llama_context *g_context = nullptr;
common_batch g_batch;
common_chat_templates_ptr g_templates;
common_sampler *g_sampler = nullptr;
int g_n_ctx = 2048;

std::vector<common_chat_msg> g_msgs;
llama_pos g_system_pos = 0;
llama_pos g_pos = 0;
llama_pos g_stop_pos = 0;
std::string g_pending_utf8;
std::ostringstream g_assistant;
bool g_turn_open = false;

// GetStringUTFChars returns "modified UTF-8": an emoji comes out as two 3-byte surrogates,
// which the tokenizer sees as garbage. Read UTF-16 and encode real UTF-8.
std::string jstr(JNIEnv *env, jstring s) {
    if (!s) return {};
    const jsize n = env->GetStringLength(s);
    const jchar *c = env->GetStringChars(s, nullptr);
    std::string out;
    out.reserve(n * 3);
    for (jsize i = 0; i < n; i++) {
        uint32_t cp = c[i];
        if (cp >= 0xD800 && cp <= 0xDBFF && i + 1 < n && c[i + 1] >= 0xDC00 && c[i + 1] <= 0xDFFF) {
            cp = 0x10000 + ((cp - 0xD800) << 10) + (c[i + 1] - 0xDC00);
            i++;
        } else if (cp >= 0xD800 && cp <= 0xDFFF) {
            cp = 0xFFFD;  // lone surrogate
        }
        if (cp < 0x80) out += (char) cp;
        else if (cp < 0x800) { out += (char) (0xC0 | (cp >> 6)); out += (char) (0x80 | (cp & 0x3F)); }
        else if (cp < 0x10000) {
            out += (char) (0xE0 | (cp >> 12)); out += (char) (0x80 | ((cp >> 6) & 0x3F)); out += (char) (0x80 | (cp & 0x3F));
        } else {
            out += (char) (0xF0 | (cp >> 18)); out += (char) (0x80 | ((cp >> 12) & 0x3F));
            out += (char) (0x80 | ((cp >> 6) & 0x3F)); out += (char) (0x80 | (cp & 0x3F));
        }
    }
    env->ReleaseStringChars(s, c);
    return out;
}

bool has_template() {
    return g_templates && common_chat_templates_was_explicit(g_templates.get());
}

// Formats one message with the model's chat template. Tries the Jinja engine
// first (covers most modern templates), then the legacy detector, then raw text.
std::string format_msg(const std::string &role, const std::string &content, bool add_ass) {
    common_chat_msg msg;
    msg.role = role;
    msg.content = content;
    std::string out;
    try {
        out = common_chat_format_single(g_templates.get(), g_msgs, msg, add_ass, true);
    } catch (const std::exception &e) {
        LOGw("jinja template failed (%s), trying legacy", e.what());
        try {
            out = common_chat_format_single(g_templates.get(), g_msgs, msg, add_ass, false);
        } catch (const std::exception &e2) {
            LOGw("legacy template failed (%s), using raw text", e2.what());
            out = content + "\n";
        }
    }
    g_msgs.push_back(msg);
    return out;
}

std::string add_and_format(const char *role, const std::string &content) {
    return format_msg(role, content, std::string(role) == "user");
}

// Recurrent/hybrid models (e.g. Qwen3.5) cannot drop part of their memory.
bool can_shift() {
#ifdef LOCALLLM_FORCE_NO_SHIFT
    return false;  // smoke test: exercise rebuild_context()
#else
    return llama_memory_can_shift(llama_get_memory(g_context));
#endif
}

// Drop the older half of the conversation after the system prompt.
void shift_context() {
    const int n_discard = (g_pos - g_system_pos) / 2;
    if (n_discard <= 0) return;
    auto *mem = llama_get_memory(g_context);
    llama_memory_seq_rm(mem, 0, g_system_pos, g_system_pos + n_discard);
    llama_memory_seq_add(mem, 0, g_system_pos + n_discard, g_pos, -n_discard);
    g_pos -= n_discard;
    g_stop_pos -= n_discard;
}

int decode(const llama_tokens &tokens, bool last_logit) {
    for (int i = 0; i < (int) tokens.size(); i += BATCH_SIZE) {
        const int n = std::min((int) tokens.size() - i, BATCH_SIZE);
        if (g_pos + n >= g_n_ctx - OVERFLOW_HEADROOM) {
            if (!can_shift()) return 1;
            shift_context();
        }
        g_batch.clear();
        for (int j = 0; j < n; j++) {
            const bool want = last_logit && (i + j == (int) tokens.size() - 1);
            g_batch.add(tokens[i + j], g_pos + j, 0, want);
        }
        if (llama_process(g_context, LLAMA_PROCESS_TYPE_DECODE, g_batch.get()) != 0) return 1;
        g_pos += n;
    }
    return 0;
}

// For models that cannot shift: clear the memory and re-feed the system
// prompt plus the newest messages that fit in a third of the context.
void rebuild_context() {
    auto old = g_msgs;
    llama_memory_clear(llama_get_memory(g_context), true);
    g_msgs.clear();
    g_pos = g_system_pos = 0;
    if (!has_template()) return;
    size_t start = 0;
    if (!old.empty() && old[0].role == "system") {
        decode(common_tokenize(g_context, format_msg("system", old[0].content, false), true, true), false);
        g_system_pos = g_pos;
        start = 1;
    }
    const int budget = g_n_ctx / 3;
    int used = 0;
    size_t from = old.size();
    while (from > start) {
        const int n = (int) common_tokenize(g_context, old[from - 1].content, false, false).size() + 8;
        if (used + n > budget) break;
        used += n;
        from--;
    }
    while (from < old.size() && old[from].role != "user") from++;  // a reply never comes first
    for (size_t i = from; i < old.size(); i++) {
        const auto text = format_msg(old[i].role, old[i].content, false);
        decode(common_tokenize(g_context, text, g_pos == 0, true), false);
    }
    LOGi("context rebuilt: %d tokens, %zu messages kept", (int) g_pos, old.size() - from);
}

bool valid_utf8(const std::string &s) {
    const auto *b = (const unsigned char *) s.data();
    const auto *end = b + s.size();
    while (b < end) {
        int n;
        if ((*b & 0x80) == 0x00) n = 1;
        else if ((*b & 0xE0) == 0xC0) n = 2;
        else if ((*b & 0xF0) == 0xE0) n = 3;
        else if ((*b & 0xF8) == 0xF0) n = 4;
        else return false;
        if (end - b < n) return false;
        for (int i = 1; i < n; i++) if ((b[i] & 0xC0) != 0x80) return false;
        b += n;
    }
    return true;
}

// NewStringUTF wants "modified UTF-8": a 4-byte sequence (emoji) or a NUL byte in model
// output can abort the app. Convert to UTF-16 ourselves and use NewString instead.
jstring to_jstring(JNIEnv *env, const std::string &s) {
    std::u16string out;
    out.reserve(s.size());
    const auto *b = (const unsigned char *) s.data();
    const auto *end = b + s.size();
    while (b < end) {
        uint32_t cp;
        int n;
        if (*b < 0x80) { cp = *b; n = 1; }
        else if ((*b & 0xE0) == 0xC0) { cp = *b & 0x1F; n = 2; }
        else if ((*b & 0xF0) == 0xE0) { cp = *b & 0x0F; n = 3; }
        else if ((*b & 0xF8) == 0xF0) { cp = *b & 0x07; n = 4; }
        else { out.push_back(0xFFFD); b++; continue; }
        if (end - b < n) { out.push_back(0xFFFD); break; }
        for (int i = 1; i < n; i++) cp = (cp << 6) | (b[i] & 0x3F);
        b += n;
        if (cp >= 0x10000) {
            cp -= 0x10000;
            out.push_back((char16_t) (0xD800 + (cp >> 10)));
            out.push_back((char16_t) (0xDC00 + (cp & 0x3FF)));
        } else {
            out.push_back((char16_t) cp);
        }
    }
    return env->NewString((const jchar *) out.data(), (jsize) out.size());
}

void reset_chat() {
    g_msgs.clear();
    g_system_pos = g_pos = g_stop_pos = 0;
    g_pending_utf8.clear();
    g_assistant.str("");
    g_turn_open = false;
    if (g_context) llama_memory_clear(llama_get_memory(g_context), false);
}

void free_all() {
    reset_chat();
    if (g_sampler) { common_sampler_free(g_sampler); g_sampler = nullptr; }
    g_templates.reset();
    g_batch = common_batch();
    if (g_context) { llama_free(g_context); g_context = nullptr; }
    if (g_model) { llama_model_free(g_model); g_model = nullptr; }
}

}  // namespace

#define JNI_FN(ret, name) extern "C" JNIEXPORT ret JNICALL Java_app_localllm_engine_LlamaNative_##name

// C++ exceptions must never cross into the JVM: that aborts the whole app.
#define GUARD_BEGIN try {
#define GUARD_END(fail) } catch (const std::exception &e) { LOGe("%s: %s", __func__, e.what()); return fail; } \
                        catch (...) { LOGe("%s: unknown error", __func__); return fail; }

// safe: after a native crash, load the plain ARMv8.2 CPU build (no SVE/SME) instead of the
// best variant for this CPU. Returns the CPU features in use, for the crash report.
JNI_FN(jstring, nativeInit)(JNIEnv *env, jobject, jstring native_lib_dir, jboolean safe) {
    llama_log_set(aichat_android_log_callback, nullptr);
    const auto dir = jstr(env, native_lib_dir);
    std::string note;
#if defined(__aarch64__) && defined(__linux__)
    // KleidiAI picks SME matmul kernels at run time. CPUs with SME but without SME2
    // (Snapdragon 8 Elite Gen 5) crash with SIGILL in such kernels in other apps: keep
    // KleidiAI on NEON/i8mm there. Must be set before the CPU backend reads it.
    const unsigned long hw2 = getauxval(AT_HWCAP2);
    const bool sme = hw2 & (1UL << 23);   // HWCAP2_SME
    const bool sme2 = hw2 & (1UL << 37);  // HWCAP2_SME2
    if ((sme && !sme2) || safe) {
        setenv("GGML_KLEIDIAI_SME", "0", 1);
        note += "kleidiai-sme=off ";
    }
    note += sme ? (sme2 ? "sme2 " : "sme ") : "";
#endif
    bool loaded = false;
    if (safe) {
        const auto lib = dir + "/libggml-cpu-android_armv8.2_2.so";
        loaded = ggml_backend_load(lib.c_str()) != nullptr;
        note += loaded ? "cpu=armv8.2 (seguro) " : "cpu=seguro-indisponivel ";
    }
    if (!loaded) ggml_backend_load_all_from_path(dir.c_str());
    llama_backend_init();
    return to_jstring(env, note);
}

JNI_FN(jint, nativeLoad)(JNIEnv *env, jobject, jstring jpath, jint n_ctx, jint n_threads,
                         jfloat temp, jboolean lite) {
    GUARD_BEGIN
    free_all();
    const auto path = jstr(env, jpath);

    auto mparams = llama_model_default_params();
    mparams.load_mode = LLAMA_LOAD_MODE_MMAP;
    if (lite) {
        // Read big tensors on demand and keep weights only in the page cache, so
        // Android can evict them under pressure instead of killing the app.
        mparams.lazy_mode = LLAMA_LAZY_MODE_ON;
        mparams.use_extra_bufts = false;
    }
    g_model = llama_model_load_from_file(path.c_str(), mparams);
    if (!g_model) return 1;

    g_n_ctx = std::min<int>(n_ctx, llama_model_n_ctx_train(g_model));
    auto cparams = llama_context_default_params();
    cparams.n_ctx = g_n_ctx;
    cparams.n_batch = BATCH_SIZE;
    cparams.n_ubatch = BATCH_SIZE;
    cparams.n_threads = n_threads;
    cparams.n_threads_batch = n_threads;
    cparams.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_AUTO;
    if (lite) {
        cparams.type_k = GGML_TYPE_Q8_0;
        cparams.type_v = GGML_TYPE_Q8_0;
    }
    g_context = llama_init_from_model(g_model, cparams);
    if (!g_context && lite) {
        // Quantized KV needs head sizes divisible by 32; fall back to f16.
        LOGw("q8_0 KV cache rejected, retrying with f16");
        cparams.type_k = GGML_TYPE_F16;
        cparams.type_v = GGML_TYPE_F16;
        g_context = llama_init_from_model(g_model, cparams);
    }
    if (!g_context) { free_all(); return 2; }

    g_batch = common_batch(g_context);
    g_templates = common_chat_templates_init(g_model, "");
    common_params_sampling sp;
    sp.temp = temp;
    sp.top_p = 0.95f;
    sp.min_p = 0.05f;
    g_sampler = common_sampler_init(g_model, sp);
    if (!g_sampler) { free_all(); return 3; }
    reset_chat();
    return 0;
    GUARD_END((free_all(), 4))
}

JNI_FN(jint, nativeSetSystemPrompt)(JNIEnv *env, jobject, jstring jprompt) {
    GUARD_BEGIN
    if (!g_context) return 1;
    reset_chat();
    const auto prompt = jstr(env, jprompt);
    if (prompt.empty()) return 0;
    const bool tmpl = has_template();
    const auto text = tmpl ? add_and_format("system", prompt) : prompt;
    const auto tokens = common_tokenize(g_context, text, true, tmpl);
    if ((int) tokens.size() > g_n_ctx / 2) return 2;
    if (decode(tokens, false)) return 3;
    g_system_pos = g_pos;
    return 0;
    GUARD_END(5)
}

JNI_FN(jint, nativeStartTurn)(JNIEnv *env, jobject, jstring jprompt, jint n_predict) {
    GUARD_BEGIN
    if (!g_context) return 1;
    g_pending_utf8.clear();
    g_assistant.str("");
    const auto prompt = jstr(env, jprompt);
    const bool tmpl = has_template();
    if (!can_shift()) {
        const int need = (int) common_tokenize(g_context, prompt, false, false).size() + 64 +
                         std::min<int>(n_predict, g_n_ctx / 4);
        if (g_pos + need >= g_n_ctx - OVERFLOW_HEADROOM) rebuild_context();
    }
    const auto text = tmpl ? add_and_format("user", prompt) : prompt;
    auto tokens = common_tokenize(g_context, text, g_pos == 0, tmpl);
    const int max_tokens = g_n_ctx - OVERFLOW_HEADROOM - 64;
    if ((int) tokens.size() > max_tokens) tokens.resize(max_tokens);
    if (decode(tokens, true)) return 2;
    g_stop_pos = g_pos + n_predict;
    g_turn_open = true;
    return 0;
    GUARD_END(5)
}

// Returns the next piece of text, "" when the token is an incomplete UTF-8
// sequence, or null when the turn is over.
JNI_FN(jstring, nativeNextToken)(JNIEnv *env, jobject) {
    GUARD_BEGIN
    if (!g_context || !g_turn_open) return nullptr;
    if (g_pos >= g_n_ctx - OVERFLOW_HEADROOM) {
        if (!can_shift()) return nullptr;  // reply ends; the next turn rebuilds the context
        shift_context();
    }
    if (g_pos >= g_stop_pos) return nullptr;

    const auto id = common_sampler_sample(g_sampler, g_context, -1);
    common_sampler_accept(g_sampler, id, true);
    if (llama_vocab_is_eog(llama_model_get_vocab(g_model), id)) return nullptr;

    g_batch.clear();
    g_batch.add(id, g_pos, 0, true);
    if (llama_process(g_context, LLAMA_PROCESS_TYPE_DECODE, g_batch.get()) != 0) return nullptr;
    g_pos++;

    g_pending_utf8 += common_token_to_piece(g_context, id);
    if (!valid_utf8(g_pending_utf8)) {
        // A token can end mid-character; give up after 4 bytes so a broken byte cannot stall.
        if (g_pending_utf8.size() < 4) return to_jstring(env, "");
    }
    jstring out = to_jstring(env, g_pending_utf8);
    g_assistant << g_pending_utf8;
    g_pending_utf8.clear();
    return out;
    GUARD_END(nullptr)
}

// Closes the turn (normal end or cancel) and stores the reply in the history.
JNI_FN(void, nativeEndTurn)(JNIEnv *, jobject) {
    if (!g_turn_open) return;
    g_turn_open = false;
    if (has_template()) {
        common_chat_msg msg;
        msg.role = "assistant";
        msg.content = g_assistant.str();
        g_msgs.push_back(msg);
    }
}

JNI_FN(void, nativeResetChat)(JNIEnv *, jobject) { reset_chat(); }

// Re-feeds an earlier message (after a reset), without generating anything.
JNI_FN(jint, nativeAppendHistory)(JNIEnv *env, jobject, jstring jrole, jstring jcontent) {
    GUARD_BEGIN
    if (!g_context) return 1;
    const auto role = jstr(env, jrole);
    const auto content = jstr(env, jcontent);
    if (!has_template()) return 0;
    const auto text = format_msg(role, content, false);
    const auto tokens = common_tokenize(g_context, text, g_pos == 0, true);
    return decode(tokens, false) ? 2 : 0;
    GUARD_END(5)
}

JNI_FN(void, nativeUnload)(JNIEnv *, jobject) { free_all(); }

JNI_FN(jstring, nativeSystemInfo)(JNIEnv *env, jobject) {
    return env->NewStringUTF(llama_print_system_info());
}

// Quick speed test: prompt processing (pp) and generation (tg), tokens/s.
// llama-bench style run on the loaded model: [pp t/s mean, pp sd, tg t/s mean, tg sd,
// model bytes, params]. Prompt tokens go in BATCH_SIZE chunks; the KV cache is cleared
// before each repetition, so the chat must be replayed afterwards (Kotlin does it).
JNI_FN(jdoubleArray, nativeBench)(JNIEnv *env, jobject, jint pp, jint tg, jint reps) {
    GUARD_BEGIN
    if (!g_context) return nullptr;
    pp = std::max(1, std::min<int>(pp, g_n_ctx - tg - OVERFLOW_HEADROOM));
    tg = std::max(1, std::min<int>(tg, g_n_ctx - pp - OVERFLOW_HEADROOM));
    reps = std::max(1, std::min<int>(reps, 10));
    const int n_vocab = llama_vocab_n_tokens(llama_model_get_vocab(g_model));
    std::vector<double> pps, tgs;
    common_batch batch(g_context);
    for (int r = 0; r < reps; r++) {
        reset_chat();
        const auto t0 = ggml_time_us();
        for (int i = 0; i < pp; i += BATCH_SIZE) {
            batch.clear();
            const int n = std::min(BATCH_SIZE, pp - i);
            for (int j = 0; j < n; j++) batch.add((i + j) % n_vocab, i + j, 0, i + j == pp - 1);
            if (llama_process(g_context, LLAMA_PROCESS_TYPE_DECODE, batch.get()) != 0) return nullptr;
        }
        const auto t1 = ggml_time_us();
        for (int i = 0; i < tg; i++) {
            batch.clear();
            batch.add(i % n_vocab, pp + i, 0, true);
            if (llama_process(g_context, LLAMA_PROCESS_TYPE_DECODE, batch.get()) != 0) return nullptr;
        }
        const auto t2 = ggml_time_us();
        pps.push_back(pp / std::max(1e-9, (t1 - t0) / 1e6));
        tgs.push_back(tg / std::max(1e-9, (t2 - t1) / 1e6));
    }
    reset_chat();
    auto mean_sd = [](const std::vector<double> &v, double &m, double &sd) {
        m = 0; for (double x : v) m += x; m /= v.size();
        sd = 0; for (double x : v) sd += (x - m) * (x - m);
        sd = v.size() > 1 ? std::sqrt(sd / (v.size() - 1)) : 0;
    };
    double out[6];
    mean_sd(pps, out[0], out[1]);
    mean_sd(tgs, out[2], out[3]);
    out[4] = (double) llama_model_size(g_model);
    out[5] = (double) llama_model_n_params(g_model);
    jdoubleArray arr = env->NewDoubleArray(6);
    env->SetDoubleArrayRegion(arr, 0, 6, out);
    return arr;
    GUARD_END(nullptr)
}
