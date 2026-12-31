#include "tinyasr.h"
#include <jni.h>
#include <algorithm>
#include <cstdio>
#include <cstring>
#include <ctime>
#include <sched.h>
#include <string>
#include <vector>

// Speech to text for TinyAsr.kt, which makes every call from one thread.
static tinyasr_models * models;
static tinyasr_session * turn;

// Android moves threads between fast and slow cores, and the model is several times slower on the slow ones.
static int use_fast_cores() {
    int cap[CPU_SETSIZE], n = 0, top = 0, fast = 0;
    for (; n < CPU_SETSIZE; n++) {
        char path[64];
        snprintf(path, sizeof path, "/sys/devices/system/cpu/cpu%d/cpu_capacity", n);
        FILE * f = fopen(path, "r");
        if (!f) break;
        if (fscanf(f, "%d", &cap[n]) != 1) cap[n] = 0;
        fclose(f);
        top = std::max(top, cap[n]);
    }
    cpu_set_t set;
    CPU_ZERO(&set);
    for (int i = 0; i < n; i++) if (top > 0 && cap[i] * 10 >= top * 9) { CPU_SET(i, &set); fast++; }
    if (fast) sched_setaffinity(0, sizeof set, &set);
    return fast;
}

// The engine spends less time on second looks when it sees that the phone is slow.
static double seconds() {
    timespec t{};
    clock_gettime(CLOCK_MONOTONIC, &t);
    return (double) t.tv_sec + (double) t.tv_nsec / 1e9;
}

static std::string str(JNIEnv * e, jstring s) {
    const char * c = e->GetStringUTFChars(s, nullptr);
    std::string r = c ? c : "";
    if (c) e->ReleaseStringUTFChars(s, c);
    return r;
}
static void end_turn() { tinyasr_session_free(turn); turn = nullptr; }

#define FN(r, name) extern "C" JNIEXPORT r JNICALL Java_com_ehti_petpal_TinyAsr_##name

FN(void, unload)(JNIEnv *, jobject) { end_turn(); tinyasr_free(models); models = nullptr; }

FN(jboolean, load)(JNIEnv * e, jobject, jstring model, jstring vad) {
    end_turn(); tinyasr_free(models);
    models = tinyasr_load_file(str(e, model).c_str(), str(e, vad).c_str(), nullptr, 0);
    if (models) tinyasr_set_threads(models, (uint32_t) std::clamp(use_fast_cores(), 1, 2));
    return models != nullptr;
}

FN(jboolean, begin)(JNIEnv * e, jobject, jstring language) {
    end_turn();
    turn = tinyasr_session_new(models, str(e, language).c_str(), seconds, 0, 1, nullptr, 0);
    return turn != nullptr;
}

// What changed, as the JSON events described in tinyasr.h. No sound means the turn is over.
FN(jbyteArray, hear)(JNIEnv * e, jobject, jfloatArray sound) {
    if (!turn) return nullptr;
    const char * events;
    if (sound) {
        std::vector<float> pcm(e->GetArrayLength(sound));
        e->GetFloatArrayRegion(sound, 0, (jsize) pcm.size(), pcm.data());
        events = tinyasr_session_push(turn, pcm.data(), pcm.size());
    } else events = tinyasr_session_finish(turn);
    jbyteArray r = nullptr;
    if (events) {
        r = e->NewByteArray((jsize) strlen(events));
        if (r) e->SetByteArrayRegion(r, 0, (jsize) strlen(events), (const jbyte *) events);
    }
    if (!sound) end_turn();
    return r;
}
