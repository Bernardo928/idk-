// JNI bridge between the app (app.localllm.engine.LlamaNative) and llama.cpp.
// Based on llama.cpp examples/llama.android (MIT), adapted for:
//  - configurable context size, threads, temperature
//  - "lite mode" for low-RAM phones: lazy tensor reads from storage, no weight
//    repacking (keeps weights in the page cache only), quantized KV cache
//  - stateless turns: the caller sends the whole conversation every time, the chat template
//    renders all of it and only the part that differs from the memory is read again
#include <android/log.h>
#include <jni.h>
#include <sys/mman.h>

#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <functional>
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

// Why a reply ended (see LlamaNative.nativeFinishReason).
constexpr int FINISH_END = 0, FINISH_LENGTH = 1, FINISH_CANCELLED = 2, FINISH_FAILURE = 3;

llama_model *g_model = nullptr;
llama_context *g_context = nullptr;
common_batch g_batch;
common_chat_templates_ptr g_templates;
common_sampler *g_sampler = nullptr;
float g_temp = 0.7f;
int g_n_ctx = 2048;

// Tokens in the memory, in order: position i holds g_cached[i].
llama_tokens g_cached;

// Memories that cannot drop just their tail (recurrent/hybrid, e.g. Qwen3.5) keep one restore
// point: the state right before the generation marker of the last conversation they read.
struct Checkpoint {
    int n = -1;  // tokens in the memory when it was taken; -1 = none
    std::vector<uint8_t> data;
} g_ckpt;
#ifdef LOCALLLM_FORCE_NO_SHIFT
int g_forced_ok = -1;  // smoke test: tail removal is refused except at the restored point
#endif

// Only these two are touched from another thread.
std::atomic<bool> g_cancel{false};
std::atomic<int> g_progress{0};

bool g_turn_open = false;
int g_finish = FINISH_FAILURE;
int g_n_gen = 0, g_n_gen_max = 0;
int g_reused = 0, g_read = 0;  // last turn: tokens kept from the memory / read anew
std::string g_open_piece;      // reasoning opening that the generation marker already wrote
std::string g_pending_utf8;

// Oldest messages left out of the last conversation (after the system message), kept so the
// next turns cut at the same place and the memory stays reusable. g_drop_hash guards against
// a different conversation.
int g_drop = 0;
size_t g_drop_hash = 0;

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

// Recurrent/hybrid models (e.g. Qwen3.5) cannot drop part of their memory.
bool can_shift() {
#ifdef LOCALLLM_FORCE_NO_SHIFT
    return false;  // smoke test: exercise the restore point
#else
    return llama_memory_can_shift(llama_get_memory(g_context));
#endif
}

bool ends_with(const std::string &s, const std::string &suffix) {
    return s.size() >= suffix.size() && s.compare(s.size() - suffix.size(), suffix.size(), suffix) == 0;
}

// The conversation as the template renders it, ready for the model.
struct Rendered {
    common_chat_prompt prompt;  // up to and including the generation marker
    std::string generation_prompt;
    std::string thinking_start;
};

// Without a chat template in the model file: plain text, last line left open for the reply.
Rendered render_plain(const std::vector<common_chat_msg> &msgs) {
    std::string text;
    for (const auto &m : msgs) {
        text += (m.role == "user" ? "User: " : m.role == "assistant" ? "Assistant: " : "") + m.content + "\n";
    }
    text += "Assistant:";
    return {common_chat_prompt(text), "Assistant:", ""};
}

Rendered render(const std::vector<common_chat_msg> &msgs, bool think) {
    if (!has_template()) return render_plain(msgs);
    auto attempt = [&](const std::vector<common_chat_msg> &m) {
        common_chat_templates_inputs in;
        in.messages = m;
        in.add_generation_prompt = true;
        in.use_jinja = true;
        in.enable_thinking = think;
        auto p = common_chat_templates_apply(g_templates.get(), in);
        return Rendered{std::move(p.prompt), std::move(p.generation_prompt), std::move(p.thinking_start_tag)};
    };
    try {
        return attempt(msgs);
    } catch (const std::exception &e) {
        LOGw("chat template failed (%s), retrying without the system role", e.what());
    }
    // Some templates reject the system role (or refuse it before a user message):
    // put its text at the start of the first user message instead.
    auto merged = msgs;
    if (merged.size() > 1 && merged[0].role == "system") {
        for (size_t i = 1; i < merged.size(); i++) {
            if (merged[i].role != "user") continue;
            merged[i].content = merged[0].content + "\n\n" + merged[i].content;
            merged.erase(merged.begin());
            try {
                return attempt(merged);
            } catch (const std::exception &e) {
                LOGw("chat template failed again (%s), using plain text", e.what());
            }
            break;
        }
    }
    return render_plain(msgs);
}

// Tokens of a rendered prompt. Template text may carry special tokens; what the person wrote
// must not (a typed "<|im_end|>" stays plain text). BOS/EOS go around the whole sequence.
llama_tokens tokenize_prompt(const common_chat_prompt &prompt) {
    const auto *vocab = llama_model_get_vocab(g_model);
    llama_tokens out;
    if (llama_vocab_get_add_bos(vocab)) out.push_back(llama_vocab_bos(vocab));
    for (const auto &part : prompt.parts) {
        const auto t = common_tokenize(vocab, part.text, false, !part.is_input());
        out.insert(out.end(), t.begin(), t.end());
    }
    if (llama_vocab_get_add_eos(vocab)) out.push_back(llama_vocab_eos(vocab));
    return out;
}

// Removes everything from position p on. False when this memory cannot (see Checkpoint).
bool rm_tail(llama_pos p) {
#ifdef LOCALLLM_FORCE_NO_SHIFT
    if (p < (llama_pos) g_cached.size() && p != g_forced_ok) return false;
#endif
    return llama_memory_seq_rm(llama_get_memory(g_context), 0, p, -1);
}

void forget_checkpoint() {
    g_ckpt = Checkpoint();  // assigning a new one gives its memory back, clearing the vector would not
}

void clear_memory() {
    llama_memory_clear(llama_get_memory(g_context), true);
    g_cached.clear();
    forget_checkpoint();
}

void take_checkpoint() {
    const auto flags = LLAMA_STATE_SEQ_FLAGS_PARTIAL_ONLY;
    g_ckpt.data.resize(llama_state_seq_get_size_ext(g_context, 0, flags));
    const size_t n = llama_state_seq_get_data_ext(g_context, g_ckpt.data.data(), g_ckpt.data.size(), 0, flags);
    if (n != g_ckpt.data.size()) { forget_checkpoint(); return; }
    g_ckpt.n = (int) g_cached.size();
    LOGi("restore point at %d tokens, %.1f MB", g_ckpt.n, g_ckpt.data.size() / 1048576.0);
}

bool restore_checkpoint() {
    const auto flags = LLAMA_STATE_SEQ_FLAGS_PARTIAL_ONLY;
    if (g_ckpt.n < 0) return false;
    if (!g_ckpt.data.empty() &&
        llama_state_seq_set_data_ext(g_context, g_ckpt.data.data(), g_ckpt.data.size(), 0, flags) != g_ckpt.data.size())
        return false;
#ifdef LOCALLLM_FORCE_NO_SHIFT
    g_forced_ok = g_ckpt.n;
#endif
    return true;
}

// Brings the memory to its first n tokens, or less when it cannot. Returns how many are kept.
int truncate_memory(int n) {
    if (n >= (int) g_cached.size()) return (int) g_cached.size();
    if (rm_tail(n)) {
        g_cached.resize(n);
    } else if (g_ckpt.n >= 0 && g_ckpt.n <= n && restore_checkpoint() && rm_tail(g_ckpt.n)) {
        // A failed removal may have dropped part of the memory already; the restore point
        // plus a removal from there on leaves a state that is known.
        g_cached.resize(g_ckpt.n);
    } else {
        clear_memory();
    }
#ifdef LOCALLLM_FORCE_NO_SHIFT
    g_forced_ok = -1;
#endif
    if (g_ckpt.n > (int) g_cached.size()) forget_checkpoint();
    return (int) g_cached.size();
}

// After an aborted or failed decode: back to the tokens known to be in the memory.
void recover_memory() {
    const int known = (int) g_cached.size();
    if (!rm_tail(known)) clear_memory();
}

// Reads toks[from, to) into the memory. 0 = ok, 1 = failure, 2 = cancelled.
int decode(const llama_tokens &toks, int from, int to, bool last_logit) {
    for (int i = from; i < to; i += BATCH_SIZE) {
        if (g_cancel.load()) { recover_memory(); return 2; }
        const int n = std::min(to - i, BATCH_SIZE);
        g_batch.clear();
        for (int j = 0; j < n; j++) g_batch.add(toks[i + j], i + j, 0, last_logit && i + j == to - 1);
        if (llama_process(g_context, LLAMA_PROCESS_TYPE_DECODE, g_batch.get()) != 0) {
            const bool cancelled = g_cancel.load();
            recover_memory();
            return cancelled ? 2 : 1;
        }
        g_cached.insert(g_cached.end(), toks.begin() + i, toks.begin() + i + n);
        g_progress = (int) ((int64_t) 100 * (i + n) / (int64_t) toks.size());
    }
    return 0;
}

common_sampler *make_sampler(float temp) {
    common_params_sampling sp;
    sp.temp = temp;
    sp.top_p = 0.95f;
    sp.min_p = 0.05f;
    return common_sampler_init(g_model, sp);
}

// Frees the file pages the model mapping already faulted in. Weights that were repacked
// into private memory (the fast path) do not need them any more; anything still read from
// the file faults back in from the page cache. Read-only mappings only: nothing is lost.
void drop_file_pages(const std::string &path) {
    char *real = realpath(path.c_str(), nullptr);
    const std::string want = real ? real : path;
    free(real);
    FILE *f = fopen("/proc/self/maps", "r");
    if (!f) return;
    char line[4096];
    size_t freed = 0;
    while (fgets(line, sizeof line, f)) {
        unsigned long lo, hi;
        char perms[8];
        int off = 0;
        if (sscanf(line, "%lx-%lx %7s %*s %*s %*s %n", &lo, &hi, perms, &off) < 3 || off == 0) continue;
        std::string name = line + off;
        while (!name.empty() && (name.back() == '\n' || name.back() == ' ')) name.pop_back();
        if (name != want || perms[0] != 'r' || perms[1] == 'w') continue;
        if (madvise((void *) lo, hi - lo, MADV_DONTNEED) == 0) freed += hi - lo;
    }
    fclose(f);
    LOGi("released %.0f MB of mapped file pages", freed / 1048576.0);
}

// Length of the part of s that does not end in the middle of a UTF-8 character. The unfinished
// tail is at most 3 bytes, so a broken byte cannot stall the reply.
size_t complete_utf8_prefix(const std::string &s) {
    const size_t n = s.size();
    for (size_t back = 1; back <= std::min<size_t>(3, n); back++) {
        const auto c = (unsigned char) s[n - back];
        if ((c & 0xC0) == 0x80) continue;  // continuation byte: keep looking for its first byte
        const size_t need = c >= 0xF0 ? 4 : c >= 0xE0 ? 3 : c >= 0xC0 ? 2 : 1;
        return need > back ? n - back : n;
    }
    return n;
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
        if (cp > 0x10FFFF || (cp >= 0xD800 && cp <= 0xDFFF)) cp = 0xFFFD;  // garbage bytes: no lone surrogates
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

void reset_state() {
    g_pending_utf8.clear();
    g_open_piece.clear();
    g_turn_open = false;
    g_drop = 0;
    g_drop_hash = 0;
    g_reused = g_read = 0;
    g_progress = 0;
    forget_checkpoint();
    g_cached.clear();
    if (g_context) llama_memory_clear(llama_get_memory(g_context), true);
}

void free_all() {
    reset_state();
    if (g_sampler) { common_sampler_free(g_sampler); g_sampler = nullptr; }
    g_templates.reset();
    g_batch = common_batch();
    if (g_context) { llama_free(g_context); g_context = nullptr; }
    if (g_model) { llama_model_free(g_model); g_model = nullptr; }
}

size_t hash_messages(const std::vector<common_chat_msg> &msgs, int from, int to) {
    size_t h = 0;
    for (int i = from; i < to; i++) {
        h = h * 1000003u ^ std::hash<std::string>()(msgs[i].role);
        h = h * 1000003u ^ std::hash<std::string>()(msgs[i].content);
    }
    return h;
}

// One conversation rendered and tokenized, ready to be compared with the memory.
struct Built {
    llama_tokens toks;
    int boundary = -1;  // tokens before the generation marker (restore point), -1 = unknown
    std::string open;   // reasoning opening the marker ends with, handed to the app as text
};

Built build_prompt(const std::vector<common_chat_msg> &msgs, bool think, std::string prefill) {
    Rendered r = render(msgs, think);
    Built b;
    const std::string &gen = r.generation_prompt;
    const std::string &tag = r.thinking_start;
    if (!tag.empty()) {
        const auto pos = gen.rfind(tag);
        if (pos != std::string::npos && gen.find_first_not_of(" \t\r\n", pos + tag.size()) == std::string::npos)
            b.open = gen.substr(pos);
    }
    if (!prefill.empty()) {
        // The marker already opened the reasoning; the part kept from the cut reply repeats it.
        if (!b.open.empty() && prefill.compare(0, tag.size(), tag) == 0) {
            prefill.erase(0, tag.size());
            if (ends_with(b.open, "\n") && !prefill.empty() && prefill[0] == '\n') prefill.erase(0, 1);
        }
        b.open.clear();
    }
    common_chat_prompt before = r.prompt;  // without the generation marker and the reply so far
    common_chat_prompt full = r.prompt;
    full.append(prefill);
    b.toks = tokenize_prompt(full);
    if (!gen.empty() && !before.parts.empty() && !before.parts.back().is_input() && ends_with(before.parts.back().text, gen)) {
        before.parts.back().text.resize(before.parts.back().text.size() - gen.size());
        const auto pre = tokenize_prompt(before);
        size_t i = 0;
        while (i < pre.size() && i < b.toks.size() && pre[i] == b.toks[i]) i++;
        b.boundary = (int) i;
    }
    return b;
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

JNI_FN(jint, nativeLoad)(JNIEnv *env, jobject, jstring jpath, jint n_ctx, jint n_threads, jboolean lite) {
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
    auto cparams = llama_context_default_params();  // keeps swa_full = true: SWA models can drop their tail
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
    llama_set_abort_callback(g_context, [](void *) { return g_cancel.load(); }, nullptr);

    g_batch = common_batch(g_context);
    g_templates = common_chat_templates_init(g_model, "");
    g_temp = 0.7f;
    g_sampler = make_sampler(g_temp);
    if (!g_sampler) { free_all(); return 3; }
    reset_state();
    if (!lite) drop_file_pages(path);
    return 0;
    GUARD_END((free_all(), 4))
}

JNI_FN(jint, nativeStartTurn)(JNIEnv *env, jobject, jobjectArray jroles, jobjectArray jcontents, jstring jprefill,
                              jint n_predict, jfloat temp, jboolean think, jint n_threads) {
    g_cancel = false;
    g_progress = 0;
    g_finish = FINISH_FAILURE;
    g_turn_open = false;
    g_open_piece.clear();
    g_pending_utf8.clear();
    g_n_gen = g_n_gen_max = g_reused = g_read = 0;
    GUARD_BEGIN
    if (!g_context) return 1;
    const int n = env->GetArrayLength(jroles);
    if (n == 0 || n != env->GetArrayLength(jcontents)) return 2;
    std::vector<common_chat_msg> msgs(n);
    for (int i = 0; i < n; i++) {
        auto role = (jstring) env->GetObjectArrayElement(jroles, i);
        auto content = (jstring) env->GetObjectArrayElement(jcontents, i);
        msgs[i].role = jstr(env, role);
        msgs[i].content = jstr(env, content);
        env->DeleteLocalRef(role);
        env->DeleteLocalRef(content);
    }
    const auto prefill = jstr(env, jprefill);

    if (n_threads > 0) llama_set_n_threads(g_context, n_threads, n_threads);
    if (temp != g_temp) {
        if (auto *s = make_sampler(temp)) {
            common_sampler_free(g_sampler);
            g_sampler = s;
            g_temp = temp;
        }
    }

    // Room for the reply: half the context at most. When a cut reply goes on, the part already
    // written has used some of it. A conversation that does not fit loses its oldest messages,
    // never the system message nor the last one.
    const int sys = msgs[0].role == "system" ? 1 : 0;
    const int last = n - 1;
    int reserve = std::max(1, std::min<int>(n_predict, g_n_ctx / 2));
    if (!prefill.empty()) {
        const int written = (int) common_tokenize(llama_model_get_vocab(g_model), prefill, false, false).size();
        reserve = std::max(std::min(reserve, g_n_ctx / 8), reserve - written);
    }
    const int limit = g_n_ctx - OVERFLOW_HEADROOM - reserve;
    auto view = [&](int k) {
        std::vector<common_chat_msg> v;
        if (sys) v.push_back(msgs[0]);
        v.insert(v.end(), msgs.begin() + sys + k, msgs.end());
        return v;
    };
    // The next cut that leaves a user message first (or only the last message).
    auto next_cut = [&](int k) {
        k++;
        while (sys + k < last && msgs[sys + k].role != "user") k++;
        return std::min(k, last - sys);
    };
    int k = (g_drop > 0 && g_drop <= last - sys && hash_messages(msgs, sys, sys + g_drop) == g_drop_hash) ? g_drop : 0;
    Built b = build_prompt(view(k), think, prefill);
    std::vector<double> est;  // tokens per message, only when the conversation has to be cut
    while ((int) b.toks.size() > limit) {
        if (sys + k >= last) return 3;
        if (est.empty()) {
            const auto *vocab = llama_model_get_vocab(g_model);
            double sum = 0;
            for (const auto &m : msgs) {
                est.push_back((int) common_tokenize(vocab, m.content, false, false).size() + 8);
                sum += est.back();
            }
            // Calibrate against the real count: the template and the tokenizer add their own overhead.
            for (auto &e : est) e *= (double) b.toks.size() / sum;
        }
        // Aim at half the context so the same cut serves the next turns too.
        int k2 = k;
        double left = (double) b.toks.size();
        while (sys + k2 < last) {
            const int nk = next_cut(k2);
            for (int i = sys + k2; i < sys + nk; i++) left -= est[i];
            k2 = nk;
            if (left <= g_n_ctx / 2) break;
        }
        k = k2;
        b = build_prompt(view(k), think, prefill);
    }
    g_drop = k;
    g_drop_hash = hash_messages(msgs, sys, sys + k);
    if (k > 0) LOGi("conversation cut: %d oldest messages left out, %d tokens", k, (int) b.toks.size());

    const int total = (int) b.toks.size();
    int common = 0;
    while (common < total && common < (int) g_cached.size() && g_cached[common] == b.toks[common]) common++;
    if (common >= total) common = total - 1;  // the last token is read again: it gives the logits
    const int keep = truncate_memory(common);
    g_reused = keep;
    g_read = total - keep;

    int rc;
    if (!can_shift() && b.boundary > keep && b.boundary < total) {
        rc = decode(b.toks, keep, b.boundary, false);
        if (rc == 0) {
            take_checkpoint();
            rc = decode(b.toks, b.boundary, total, true);
        }
    } else {
        rc = decode(b.toks, keep, total, true);
    }
    if (rc == 2) { g_finish = FINISH_CANCELLED; return 4; }
    if (rc != 0) return 2;

    common_sampler_reset(g_sampler);
    g_n_gen_max = std::max(1, std::min<int>(n_predict, g_n_ctx - OVERFLOW_HEADROOM - total));
    g_open_piece = b.open;
    g_turn_open = true;
    g_progress = 100;
    return 0;
    GUARD_END(5)
}

// Returns the next piece of text, "" when the token is an incomplete UTF-8
// sequence, or null when the reply is over (see nativeFinishReason).
JNI_FN(jstring, nativeNextToken)(JNIEnv *env, jobject) {
    GUARD_BEGIN
    if (!g_context || !g_turn_open) return nullptr;
    if (!g_open_piece.empty()) {
        auto out = to_jstring(env, g_open_piece);
        g_open_piece.clear();
        return out;
    }
    if (g_cancel.load()) { g_finish = FINISH_CANCELLED; g_turn_open = false; return nullptr; }
    if (g_n_gen >= g_n_gen_max) { g_finish = FINISH_LENGTH; g_turn_open = false; return nullptr; }

    const auto id = common_sampler_sample(g_sampler, g_context, -1);
    common_sampler_accept(g_sampler, id, true);
    if (llama_vocab_is_eog(llama_model_get_vocab(g_model), id)) {
        g_finish = FINISH_END;
        g_turn_open = false;
        return nullptr;
    }

    g_batch.clear();
    g_batch.add(id, (llama_pos) g_cached.size(), 0, true);
    if (llama_process(g_context, LLAMA_PROCESS_TYPE_DECODE, g_batch.get()) != 0) {
        g_finish = g_cancel.load() ? FINISH_CANCELLED : FINISH_FAILURE;
        g_turn_open = false;
        recover_memory();
        return nullptr;
    }
    g_cached.push_back(id);
    g_n_gen++;

    g_pending_utf8 += common_token_to_piece(g_context, id);
    // A token can end in the middle of a character (an emoji comes as several byte tokens):
    // hand over what is complete and hold the unfinished tail for the next token.
    const size_t cut = complete_utf8_prefix(g_pending_utf8);
    if (cut == 0) return to_jstring(env, "");
    jstring out = to_jstring(env, g_pending_utf8.substr(0, cut));
    g_pending_utf8.erase(0, cut);
    return out;
    GUARD_END((g_turn_open = false, g_finish = FINISH_FAILURE, nullptr))
}

JNI_FN(jint, nativeFinishReason)(JNIEnv *, jobject) { return g_finish; }

JNI_FN(jint, nativePromptProgress)(JNIEnv *, jobject) { return g_progress.load(); }

// Any thread. Aborts the running read and makes the next piece end the reply.
JNI_FN(void, nativeCancel)(JNIEnv *, jobject) { g_cancel = true; }

JNI_FN(void, nativeUnload)(JNIEnv *, jobject) { free_all(); }

JNI_FN(jstring, nativeSystemInfo)(JNIEnv *env, jobject) {
    return env->NewStringUTF(llama_print_system_info());
}

// Quick speed test: prompt processing (pp) and generation (tg), tokens/s.
// llama-bench style run on the loaded model: [pp t/s mean, pp sd, tg t/s mean, tg sd,
// model bytes, params]. Prompt tokens go in BATCH_SIZE chunks; the KV cache is cleared
// before each repetition, so the next turn reads the whole conversation again.
JNI_FN(jdoubleArray, nativeBench)(JNIEnv *env, jobject, jint pp, jint tg, jint reps, jint n_threads) {
    GUARD_BEGIN
    if (!g_context) return nullptr;
    g_cancel = false;
    if (n_threads > 0) llama_set_n_threads(g_context, n_threads, n_threads);
    pp = std::max(1, std::min<int>(pp, g_n_ctx - tg - OVERFLOW_HEADROOM));
    tg = std::max(1, std::min<int>(tg, g_n_ctx - pp - OVERFLOW_HEADROOM));
    reps = std::max(1, std::min<int>(reps, 10));
    const int n_vocab = llama_vocab_n_tokens(llama_model_get_vocab(g_model));
    std::vector<double> pps, tgs;
    // However this ends (cancelled too), its made-up tokens must not stay in the memory.
    struct Cleanup { ~Cleanup() { reset_state(); } } cleanup;
    common_batch batch(g_context);
    for (int r = 0; r < reps; r++) {
        reset_state();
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

#ifdef LOCALLLM_TEST
// Smoke test only: "reused=<tokens kept> read=<tokens read> total=<tokens in memory>\n" followed by
// the text of the tokens in memory.
JNI_FN(jstring, nativeDebugContext)(JNIEnv *env, jobject) {
    GUARD_BEGIN
    if (!g_context) return nullptr;
    char head[96];
    snprintf(head, sizeof head, "reused=%d read=%d total=%d\n", g_reused, g_read, (int) g_cached.size());
    return to_jstring(env, head + common_detokenize(llama_model_get_vocab(g_model), g_cached, true));
    GUARD_END(nullptr)
}
#endif
