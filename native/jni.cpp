#include "engine.h"
#include "ggml-backend.h"
#include <android/log.h>
#include <jni.h>
#include <memory>
#include <mutex>

static std::unique_ptr<Engine> g;
static std::mutex gate; // stop() comes from another thread, so it must not meet a model that is being replaced
static void put(std::unique_ptr<Engine> n) {
    { std::lock_guard<std::mutex> l(gate); g.swap(n); }
}

// Real UTF-8 both ways: JNI's own string calls use a modified form that breaks on emoji.
static std::string str(JNIEnv * e, jbyteArray a) {
    jsize n = e->GetArrayLength(a);
    std::string s(n, 0);
    e->GetByteArrayRegion(a, 0, n, (jbyte *) s.data());
    return s;
}
static jbyteArray bytes(JNIEnv * e, const std::string & s) {
    jbyteArray a = e->NewByteArray((jsize) s.size());
    e->SetByteArrayRegion(a, 0, (jsize) s.size(), (const jbyte *) s.data());
    return a;
}
static void log_cb(ggml_log_level l, const char * t, void *) {
    if (l == GGML_LOG_LEVEL_WARN || l == GGML_LOG_LEVEL_ERROR) __android_log_write(ANDROID_LOG_WARN, "petpal-llama", t);
}

#define FN(r, name) extern "C" JNIEXPORT r JNICALL Java_com_ehti_petpal_Native_##name

static jbyteArray reply(JNIEnv * e, const Engine::Reply & r) {
    common_json j = {{"content", r.content}, {"thoughts", r.thoughts}, {"tool_calls", r.tool_calls}, {"error", r.error}, {"full", r.full}};
    return bytes(e, j.dump());
}

FN(jbyteArray, load)(JNIEnv * e, jobject, jbyteArray lib, jbyteArray path, jint threads, jint ctx) {
    static bool ready = false;
    if (!ready) {
        llama_log_set(log_cb, nullptr);
        ggml_backend_load_all_from_path(str(e, lib).c_str());
        llama_backend_init();
        ready = true;
    }
    put(nullptr);
    auto n = std::make_unique<Engine>();
    std::string err;
    try { err = n->load(str(e, path), threads, ctx); } catch (const std::exception & x) { err = x.what(); }
    if (err.empty()) put(std::move(n));
    return bytes(e, err);
}
FN(jbyteArray, prime)(JNIEnv * e, jobject, jbyteArray m, jbyteArray t, jboolean think) {
    return reply(e, g ? g->prime(str(e, m), str(e, t), think) : Engine::Reply{});
}
FN(jbyteArray, chat)(JNIEnv * e, jobject, jbyteArray m, jbyteArray t, jboolean think, jint max, jint maxThoughts, jfloat temp, jobject cb) {
    if (!g) return reply(e, {});
    jmethodID on = e->GetMethodID(e->GetObjectClass(cb), "onText", "(I[B)V");
    return reply(e, g->chat(str(e, m), str(e, t), think, max, maxThoughts, temp, [&](int kind, const std::string & s) {
        jbyteArray a = bytes(e, s);
        e->CallVoidMethod(cb, on, (jint) kind, a);
        e->DeleteLocalRef(a);
    }));
}
FN(void, unload)(JNIEnv *, jobject) { put(nullptr); }
FN(void, stop)(JNIEnv *, jobject) { std::lock_guard<std::mutex> l(gate); if (g) g->stop(); }
FN(void, arm)(JNIEnv *, jobject) { if (g) g->arm(); }
FN(jint, used)(JNIEnv *, jobject) { return g ? g->used() : 0; }
FN(jint, limit)(JNIEnv *, jobject) { return g ? g->limit() : 0; }
FN(jboolean, canThink)(JNIEnv *, jobject) { return g && g->can_think(); }
FN(jboolean, canUseTools)(JNIEnv *, jobject) { return g && g->can_use_tools(); }
FN(jfloat, speed)(JNIEnv *, jobject) { return g ? g->speed() : 0; }
