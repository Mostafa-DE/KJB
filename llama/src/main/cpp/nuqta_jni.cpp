// KJB's JNI for :llama (lyrify-bench handoff/readalong/reader-design-s3-final.md D): one native session per handle, the
// model and mmproj loaded once, one read at a time. The llama and mtmd calls are the scored host harness's
// (models-eval/hostjni/nuqta_host.cpp). The native callbacks only read the stop flag and raise the progress count.
#include <jni.h>

#include "llama.h"
#include "mtmd.h"
#include "mtmd-helper.h"

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstring>
#include <exception>
#include <memory>
#include <mutex>
#include <string>

namespace {

constexpr int N_CTX = 8192, N_BATCH = 2048, N_UBATCH = 512, MAX_NEW = 4096, IMAGE_MAX_TOKENS = 2048;
enum End : jlong { EOS = 0, CAP = 1, STOPPED = 2 };

struct Session {
    std::atomic<bool> stop{false}, loading{false}, has_model{false};
    // progress counts every tick; the others split it out for Nuqta.counts, and decode ticks are what is left.
    std::atomic<jlong> progress{0}, yields{0}, yields_at_read{0}, model_ticks{0}, vision_ticks{0};
    std::mutex busy;
    llama_model * model = nullptr;
    mtmd_context * vision = nullptr;
    int threads = 4;

    void unload() {
        has_model = false;
        if (vision) mtmd_free(vision);
        if (model) llama_model_free(model);
        vision = nullptr;
        model = nullptr;
    }

    ~Session() { unload(); }
};

std::mutex error_lock;
std::string last_error;

// Each load and read starts with fail(""), so a later success never reports an earlier failure.
void fail(const std::string & reason) {
    std::lock_guard<std::mutex> lock(error_lock);
    last_error = reason;
}

Session * session(jlong handle) { return reinterpret_cast<Session *>(handle); }

long ms_since(std::chrono::steady_clock::time_point start) {
    return std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now() - start).count();
}

bool model_progress(float, void * data) {
    auto * s = static_cast<Session *>(data);
    s->model_ticks.fetch_add(1, std::memory_order_relaxed);
    s->progress.fetch_add(1, std::memory_order_relaxed);
    return !s->stop.load(std::memory_order_relaxed);
}

bool vision_progress(float, void * data) {
    auto * s = static_cast<Session *>(data);
    s->vision_ticks.fetch_add(1, std::memory_order_relaxed);
    s->progress.fetch_add(1, std::memory_order_relaxed);
    return !s->stop.load(std::memory_order_relaxed);
}

// The vision encoder's eval callback. Asked about each tensor, it wants only "layer_out-<il>", exactly, so the scheduler
// yields once per encoder layer (12 for Nuqta's mmproj); after that layer it returns false, leaving the encode, once
// stopped. A false from here does not fail the encode, which is why the stop is latched and checked after it.
bool encoder_eval(ggml_tensor * t, bool ask, void * data) {
    auto * s = static_cast<Session *>(data);
    if (!ask) return !s->stop.load(std::memory_order_relaxed);
    static constexpr char LAYER_OUT[] = "layer_out-";
    const char * name = ggml_get_name(t);
    if (std::strncmp(name, LAYER_OUT, sizeof LAYER_OUT - 1) != 0) return false;
    const char * digits = name + sizeof LAYER_OUT - 1;
    if (*digits == '\0') return false;
    for (const char * c = digits; *c; c++) {
        if (*c < '0' || *c > '9') return false;
    }
    s->yields.fetch_add(1, std::memory_order_relaxed);
    s->progress.fetch_add(1, std::memory_order_relaxed);
    return true;
}

// Called after every graph node of every decode, so it stays one increment and one load.
bool decode_abort(void * data) {
    auto * s = static_cast<Session *>(data);
    s->progress.fetch_add(1, std::memory_order_relaxed);
    return s->stop.load(std::memory_order_relaxed);
}

// The length of the complete UTF-8 sequences at the front of bytes (the host harness's append_code_points).
size_t complete_utf8(const std::string & bytes) {
    size_t i = 0;
    while (i < bytes.size()) {
        unsigned char c = bytes[i];
        size_t n = c < 0x80 ? 1 : c >> 5 == 6 ? 2 : c >> 4 == 14 ? 3 : 4;
        if (i + n > bytes.size()) break;
        i += n;
    }
    return i;
}

// A copy, so no JNI pin or critical region is held while llama.cpp allocates or throws. A null array or a failed copy
// leaves a Java exception pending, which the caller returns on.
std::string copied(JNIEnv * env, jbyteArray array) {
    if (!array) {
        // A failed FindClass leaves its own error pending, which the caller returns on as well.
        if (jclass npe = env->FindClass("java/lang/NullPointerException")) env->ThrowNew(npe, "null array");
        return {};
    }
    std::string out(env->GetArrayLength(array), '\0');
    env->GetByteArrayRegion(array, 0, (jsize) out.size(), reinterpret_cast<jbyte *>(&out[0]));
    return out;
}

jlongArray result(JNIEnv * env, End end, jlong tokens, jlong image_tokens, jlong prompt_ms, jlong write_ms) {
    const jlong values[] = {end, tokens, image_tokens, prompt_ms, write_ms};
    jlongArray out = env->NewLongArray(5);
    if (out) env->SetLongArrayRegion(out, 0, 5, values);
    return out;
}

bool load(JNIEnv * env, Session * s, jbyteArray model_path, jbyteArray mmproj_path, jint threads) {
    std::unique_lock<std::mutex> lock(s->busy, std::try_to_lock);
    if (!lock) {
        fail("busy: a load or read is running on this session");
        return false;
    }
    s->stop = false;
    s->loading = true;
    struct Loaded { Session * s; ~Loaded() { s->loading = false; } } loaded{s};
    s->unload();
    s->threads = threads;

    const std::string model = copied(env, model_path);
    if (env->ExceptionCheck()) return false;
    const std::string mmproj = copied(env, mmproj_path);
    if (env->ExceptionCheck()) return false;

    llama_model_params mp = llama_model_default_params();
    mp.load_mode = LLAMA_LOAD_MODE_MMAP;
    mp.progress_callback = model_progress;
    mp.progress_callback_user_data = s;
    s->model = llama_model_load_from_file(model.c_str(), mp);
    if (!s->model || s->stop) {
        fail(s->stop ? "stopped while loading the model" : "the model did not load");
        s->unload();
        return false;
    }

    mtmd_context_params vp = mtmd_context_params_default();
    vp.use_gpu = false;
    vp.print_timings = false;
    vp.n_threads = threads;
    vp.warmup = false;
    vp.image_max_tokens = IMAGE_MAX_TOKENS;
    vp.cb_eval = encoder_eval;
    vp.cb_eval_user_data = s;
    vp.progress_callback = vision_progress;
    vp.progress_callback_user_data = s;
    s->vision = mtmd_init_from_file(mmproj.c_str(), s->model, vp);
    if (!s->vision || s->stop) {
        fail(s->stop ? "stopped while loading the mmproj" : "the mmproj did not load");
        s->unload();
        return false;
    }
    s->has_model = true;
    return true;
}

jlongArray read(JNIEnv * env, Session * s, jbyteArray rgb, jint width, jint height, jbyteArray prompt_bytes, jobject pieces) {
    std::unique_lock<std::mutex> lock(s->busy, std::try_to_lock);
    if (!lock) {
        fail("busy: a load or read is running on this session");
        return nullptr;
    }
    if (!s->has_model) {
        fail("no model loaded");
        return nullptr;
    }
    s->stop = false;
    s->yields_at_read = s->yields.load();
    const jmethodID bytes = env->GetMethodID(env->GetObjectClass(pieces), "bytes", "([B)V");
    if (!bytes) return nullptr;
    const std::string prompt = copied(env, prompt_bytes);
    if (env->ExceptionCheck()) return nullptr;

    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = N_CTX;
    cp.n_batch = N_BATCH;
    cp.n_ubatch = N_UBATCH;
    cp.n_threads = s->threads;
    cp.n_threads_batch = s->threads;
    std::unique_ptr<llama_context, decltype(&llama_free)> ctx(llama_init_from_model(s->model, cp), llama_free);
    if (!ctx) {
        fail("no llama context");
        return nullptr;
    }
    llama_set_abort_callback(ctx.get(), decode_abort, s);

    std::unique_ptr<mtmd_bitmap, decltype(&mtmd_bitmap_free)> bitmap(nullptr, mtmd_bitmap_free);
    {
        // The page copy (about 15 MB at 1920) goes as soon as the bitmap holds its own.
        const std::string pixels = copied(env, rgb);
        if (env->ExceptionCheck()) return nullptr;
        bitmap.reset(mtmd_bitmap_init(width, height, reinterpret_cast<const unsigned char *>(pixels.data())));
    }
    std::unique_ptr<mtmd_input_chunks, decltype(&mtmd_input_chunks_free)> chunks(mtmd_input_chunks_init(), mtmd_input_chunks_free);
    mtmd_input_text text = {prompt.c_str(), prompt.size(), true, true};
    const mtmd_bitmap * bitmaps[] = {bitmap.get()};

    auto start = std::chrono::steady_clock::now();
    llama_pos n_past = 0;
    if (mtmd_tokenize(s->vision, chunks.get(), &text, bitmaps, 1) != 0) {
        fail("the prompt did not tokenize");
        return nullptr;
    }
    const int32_t evaluated = mtmd_helper_eval_chunks(s->vision, ctx.get(), chunks.get(), 0, 0, N_BATCH, true, &n_past);
    // The stop is latched: whatever the encode or decode returned, a stop now ends the read with no text.
    if (s->stop) return result(env, STOPPED, 0, 0, ms_since(start), 0);
    if (evaluated != 0) {
        fail("the prompt did not evaluate");
        return nullptr;
    }
    jlong image_tokens = (jlong) mtmd_helper_get_n_tokens(chunks.get());
    for (size_t i = 0; i < mtmd_input_chunks_size(chunks.get()); i++) {
        const mtmd_input_chunk * chunk = mtmd_input_chunks_get(chunks.get(), i);
        if (mtmd_input_chunk_get_type(chunk) == MTMD_INPUT_CHUNK_TYPE_TEXT) image_tokens -= (jlong) mtmd_input_chunk_get_n_tokens(chunk);
    }
    const long prompt_ms = ms_since(start);

    start = std::chrono::steady_clock::now();
    const llama_vocab * vocab = llama_model_get_vocab(s->model);
    std::unique_ptr<llama_sampler, decltype(&llama_sampler_free)> sampler(llama_sampler_init_greedy(), llama_sampler_free);
    std::unique_ptr<llama_batch_ext, decltype(&llama_batch_ext_free)> batch(llama_batch_ext_init(ctx.get()), llama_batch_ext_free);
    std::string pending;
    End end = CAP;
    jlong tokens = 0;
    while (tokens < MAX_NEW) {
        const llama_token token = llama_sampler_sample(sampler.get(), ctx.get(), -1);
        llama_sampler_accept(sampler.get(), token);
        if (llama_vocab_is_eog(vocab, token)) {
            end = EOS;
            break;
        }
        tokens++;
        char buf[256];
        const int n = llama_token_to_piece(vocab, token, buf, sizeof buf, 0, false);
        pending.append(buf, std::max(n, 0));
        // KJB patch: text crosses JNI only as complete UTF-8 sequences, as bytes Kotlin decodes.
        const jsize whole = (jsize) complete_utf8(pending);
        jbyteArray piece = env->NewByteArray(whole);
        if (!piece) return nullptr;
        env->SetByteArrayRegion(piece, 0, whole, reinterpret_cast<const jbyte *>(pending.data()));
        pending.erase(0, whole);
        env->CallVoidMethod(pieces, bytes, piece);
        env->DeleteLocalRef(piece);
        // KJB patch: a pending Java exception ends the read; Kotlin gets it when this call returns.
        if (env->ExceptionCheck()) return nullptr;
        if (s->stop) {
            end = STOPPED;
            break;
        }
        llama_batch_ext_clear(batch.get());
        const int idx = llama_batch_ext_add_token(batch.get(), 0, token);
        llama_pos pos[4] = {n_past++, 0, 0, 0};
        llama_batch_ext_set_pos(batch.get(), idx, pos);
        llama_batch_ext_set_output_logits(batch.get(), idx, true);
        const int decoded = llama_process(ctx.get(), LLAMA_PROCESS_TYPE_DECODE, batch.get());
        if (s->stop) {
            end = STOPPED;
            break;
        }
        if (decoded != 0) {
            fail("a token did not decode");
            return nullptr;
        }
    }
    return result(env, end, tokens, image_tokens, prompt_ms, ms_since(start));
}

// KJB patch: no C++ exception crosses JNI; each entry point turns one into lastError and its failure value.
template <typename T, typename F>
T guarded(T failed, F && body) {
    try {
        return body();
    } catch (const std::exception & e) {
        fail(e.what());
    } catch (...) {
        fail("unknown native error");
    }
    return failed;
}

}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL Java_app_lyrify_llama_Nuqta_nativeCreate(JNIEnv *, jclass) {
    return guarded<jlong>(0, [] {
        static std::once_flag backend;
        std::call_once(backend, llama_backend_init);
        return reinterpret_cast<jlong>(new Session());
    });
}

// Nuqta never passes a 0 handle or a null array; these checks, and the one in copied(), guard the JNI boundary.
JNIEXPORT jboolean JNICALL Java_app_lyrify_llama_Nuqta_nativeLoad(
        JNIEnv * env, jclass, jlong handle, jbyteArray model, jbyteArray mmproj, jint threads) {
    fail("");
    if (!handle) return JNI_FALSE;
    return guarded<jboolean>(JNI_FALSE, [&] { return load(env, session(handle), model, mmproj, threads) ? JNI_TRUE : JNI_FALSE; });
}

JNIEXPORT jlongArray JNICALL Java_app_lyrify_llama_Nuqta_nativeRead(
        JNIEnv * env, jclass, jlong handle, jbyteArray rgb, jint width, jint height, jbyteArray prompt, jobject pieces) {
    fail("");
    if (!handle) return nullptr;
    return guarded<jlongArray>(nullptr, [&] { return read(env, session(handle), rgb, width, height, prompt, pieces); });
}

JNIEXPORT void JNICALL Java_app_lyrify_llama_Nuqta_nativeStop(JNIEnv *, jclass, jlong handle) {
    if (handle) session(handle)->stop = true;
}

JNIEXPORT jlong JNICALL Java_app_lyrify_llama_Nuqta_nativeProgress(JNIEnv *, jclass, jlong handle) {
    return handle ? session(handle)->progress.load(std::memory_order_relaxed) : 0;
}

JNIEXPORT jboolean JNICALL Java_app_lyrify_llama_Nuqta_nativeLoading(JNIEnv *, jclass, jlong handle) {
    return handle && session(handle)->loading ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL Java_app_lyrify_llama_Nuqta_nativeFree(JNIEnv *, jclass, jlong handle) {
    delete session(handle);
}

// As UTF-8 bytes Kotlin decodes: NewStringUTF takes modified UTF-8, and a path in an error may not be.
JNIEXPORT jbyteArray JNICALL Java_app_lyrify_llama_Nuqta_nativeLastError(JNIEnv * env, jclass) {
    std::lock_guard<std::mutex> lock(error_lock);
    jbyteArray out = env->NewByteArray((jsize) last_error.size());
    if (out) env->SetByteArrayRegion(out, 0, (jsize) last_error.size(), reinterpret_cast<const jbyte *>(last_error.data()));
    return out;
}

JNIEXPORT jlongArray JNICALL Java_app_lyrify_llama_Nuqta_nativeCounts(JNIEnv * env, jclass, jlong handle) {
    if (!handle) return env->NewLongArray(5);
    const Session * s = session(handle);
    const jlong yields = s->yields, model = s->model_ticks, vision = s->vision_ticks;
    const jlong values[] = {yields - s->yields_at_read, model, vision, s->progress - yields - model - vision, s->has_model ? 1 : 0};
    jlongArray out = env->NewLongArray(5);
    if (out) env->SetLongArrayRegion(out, 0, 5, values);
    return out;
}

}
