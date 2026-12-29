#include <llama.h>
#include <jni.h>
#include <atomic>
#include <chrono>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

using Clock = std::chrono::steady_clock;
#define JNI_METHOD extern "C" JNIEXPORT
#define API(name) Java_com_phoneonly_engine_llamacpp_Native_##name

namespace {
struct Session {
    llama_model *model = nullptr;
    llama_context *ctx = nullptr;
    llama_sampler *sampler = nullptr;
    std::atomic<bool> stop{false};
    Clock::time_point deadline = Clock::time_point::max();
    llama_token pending = LLAMA_TOKEN_NULL;
    ~Session() {
        if (sampler) llama_sampler_free(sampler);
        if (ctx) llama_free(ctx);
        if (model) llama_model_free(model);
    }
};
Session *session(jlong h) { return reinterpret_cast<Session *>(h); }
bool interrupted(void *user) {
    auto *s = static_cast<Session *>(user);
    return s->stop.load() || Clock::now() >= s->deadline;
}
std::string bytes(JNIEnv *env, jbyteArray arr) {
    std::string out(env->GetArrayLength(arr), '\0');
    env->GetByteArrayRegion(arr, 0, out.size(), reinterpret_cast<jbyte *>(out.data()));
    return out;
}
void quiet(ggml_log_level, const char *, void *) {}
void reset(Session *s) {
    if (s->sampler) llama_sampler_free(s->sampler);
    s->sampler = nullptr;
    s->pending = LLAMA_TOKEN_NULL;
    llama_memory_clear(llama_get_memory(s->ctx), true);
}
}

JNI_METHOD jlong API(open)(JNIEnv *env, jobject, jbyteArray path, jint size) {
    try {
        static std::once_flag init;
        std::call_once(init, [] { llama_log_set(quiet, nullptr); llama_backend_init(); });
        auto s = std::make_unique<Session>();
        auto params = llama_model_default_params();
        params.n_gpu_layers = 0;
        s->model = llama_model_load_from_file(bytes(env,path).c_str(), params);
        if (!s->model) return 0;
        auto c = llama_context_default_params();
        c.n_ctx = size;
        c.n_batch = c.n_ubatch = 128;
        c.n_threads = c.n_threads_batch = 4;
        c.type_k = c.type_v = GGML_TYPE_F16;
        c.offload_kqv = false;
        c.op_offload = false;
        c.abort_callback = interrupted;
        c.abort_callback_data = s.get();
        s->ctx = llama_init_from_model(s->model, c);
        if (!s->ctx || llama_n_ctx(s->ctx) != static_cast<uint32_t>(size)) return -1;
        return reinterpret_cast<jlong>(s.release());
    } catch (...) { return -1; }
}
JNI_METHOD void API(close)(JNIEnv *, jobject, jlong h) { delete session(h); }
JNI_METHOD void API(stop)(JNIEnv *, jobject, jlong h) { session(h)->stop.store(true); }
JNI_METHOD void API(arm)(JNIEnv *, jobject, jlong h, jlong timeout) {
    auto s = session(h);
    s->stop.store(false);
    s->deadline = Clock::now() + std::chrono::milliseconds(timeout);
}
JNI_METHOD jint API(status)(JNIEnv *, jobject, jlong h) {
    auto s = session(h);
    return s->stop.load() ? 1 : interrupted(s) ? 2 : 0;
}
// Return input token count, or a specific preparation error. Input is already templated.
JNI_METHOD jint API(start)(JNIEnv *env, jobject, jlong h, jbyteArray input, jbyteArray grammar,
                           jint budget, jint limit, jfloat temp, jint seed) {
    try {
        auto s = session(h);
        reset(s);
        auto vocab = llama_model_get_vocab(s->model);
        auto text = bytes(env,input);
        std::vector<llama_token> ids(budget);
        int n = llama_tokenize(vocab, text.data(), text.size(), ids.data(), budget, false, true);
        if (n <= 0 || n > budget - limit) return -2;
        s->sampler = llama_sampler_chain_init(llama_sampler_chain_default_params());
        if (grammar) {
            auto gr = llama_sampler_init_grammar(vocab, bytes(env,grammar).c_str(), "root");
            if (!gr) return -3;
            llama_sampler_chain_add(s->sampler, gr);
        }
        if (temp > 0) {
            llama_sampler_chain_add(s->sampler, llama_sampler_init_temp(temp));
            llama_sampler_chain_add(s->sampler, llama_sampler_init_dist(seed));
        } else {
            llama_sampler_chain_add(s->sampler, llama_sampler_init_greedy());
        }
        for (int i=0; i<n; i+=128) {
            if (interrupted(s)) return -1;
            auto batch = llama_batch_get_one(ids.data()+i, std::min(128,n-i));
            if (llama_decode(s->ctx,batch) != 0) return -1;
        }
        return n;
    } catch (...) { return -1; }
}
// One native token per call. A zero length array marks EOG, null signals a failure.
JNI_METHOD jbyteArray API(next)(JNIEnv *env, jobject, jlong h) {
    try {
        auto s = session(h);
        if (interrupted(s)) return nullptr;
        if (s->pending != LLAMA_TOKEN_NULL &&
            llama_decode(s->ctx,llama_batch_get_one(&s->pending,1)) != 0) return nullptr;
        if (interrupted(s)) return nullptr;
        auto vocab = llama_model_get_vocab(s->model);
        s->pending = llama_sampler_sample(s->sampler,s->ctx,-1);
        if (llama_vocab_is_eog(vocab,s->pending)) return env->NewByteArray(0);
        char piece[4096];
        int n = llama_token_to_piece(vocab,s->pending,piece,sizeof(piece),0,false);
        if (n <= 0) return nullptr;
        auto out = env->NewByteArray(n);
        if (out) env->SetByteArrayRegion(out,0,n,reinterpret_cast<const jbyte *>(piece));
        return out;
    } catch (...) { return nullptr; }
}
