#include <jni.h>
#include "matrix_engine.h"

#include <memory>
#include <string>

namespace {
std::unique_ptr<matrix::MatrixEngine> g_engine;

matrix::MatrixEngine& engine() {
    if (!g_engine) g_engine = std::make_unique<matrix::MatrixEngine>();
    return *g_engine;
}
} // namespace

extern "C" {

JNIEXPORT jstring JNICALL
Java_com_matrixsinergy_app_engine_NativeEngine_nativeGetTopology(JNIEnv* env, jobject) {
    return env->NewStringUTF(engine().topology().summary.c_str());
}

JNIEXPORT jstring JNICALL
Java_com_matrixsinergy_app_engine_NativeEngine_nativeLoadFromFd(
        JNIEnv* env, jobject, jint fd, jint nCtx, jint nBatch, jint nUbatch, jboolean useVulkan) {
    matrix::EngineConfig cfg;
    cfg.n_ctx = nCtx;
    cfg.n_batch = nBatch;
    cfg.n_ubatch = nUbatch;
    cfg.use_vulkan = (useVulkan == JNI_TRUE);

    std::string err;
    if (!engine().loadFromFd(static_cast<int>(fd), true, cfg, &err)) {
        return env->NewStringUTF(("ERROR:" + err).c_str());
    }
    const auto& p = engine().modelInfo();
    std::string ok = "OK:" + p.entry_name + "|" + std::to_string(p.data_size) +
                     "|" + std::to_string(p.tensor_count);
    return env->NewStringUTF(ok.c_str());
}

JNIEXPORT void JNICALL
Java_com_matrixsinergy_app_engine_NativeEngine_nativeGenerate(
        JNIEnv* env, jobject, jstring jPrompt, jobject callback) {
    const char* raw = env->GetStringUTFChars(jPrompt, nullptr);
    std::string prompt = raw ? raw : "";
    if (raw) env->ReleaseStringUTFChars(jPrompt, raw);

    jclass cls = env->GetObjectClass(callback);
    jmethodID mThink = env->GetMethodID(cls, "onThinkingBytes", "([B)V");
    jmethodID mContent = env->GetMethodID(cls, "onContentBytes", "([B)V");
    jmethodID mDone = env->GetMethodID(cls, "onComplete", "(DDIIZ)V");
    jmethodID mErr = env->GetMethodID(cls, "onError", "(Ljava/lang/String;)V");

    auto sendBytes = [&](jmethodID mid, const std::string& s) {
        if (s.empty() || !mid) return;
        jbyteArray arr = env->NewByteArray(static_cast<jsize>(s.size()));
        if (!arr) return;
        env->SetByteArrayRegion(arr, 0, static_cast<jsize>(s.size()),
                                reinterpret_cast<const jbyte*>(s.data()));
        env->CallVoidMethod(callback, mid, arr);
        env->DeleteLocalRef(arr);
    };

    matrix::StreamCallbacks cb;
    cb.on_thinking = [&](const std::string& t) { sendBytes(mThink, t); };
    cb.on_content = [&](const std::string& c) { sendBytes(mContent, c); };
    cb.on_complete = [&](const matrix::GenerationMetrics& m) {
        env->CallVoidMethod(callback, mDone,
                            m.ttft_ms, m.total_ms, m.prompt_tokens,
                            m.generated_tokens, m.cancelled ? JNI_TRUE : JNI_FALSE);
    };
    cb.on_error = [&](const std::string& e) {
        jstring s = env->NewStringUTF(e.c_str());
        env->CallVoidMethod(callback, mErr, s);
        env->DeleteLocalRef(s);
    };

    engine().generateStream(prompt, cb);
}

JNIEXPORT void JNICALL
Java_com_matrixsinergy_app_engine_NativeEngine_nativeCancel(JNIEnv*, jobject) {
    engine().cancelGeneration();
}

JNIEXPORT void JNICALL
Java_com_matrixsinergy_app_engine_NativeEngine_nativeSleepIdle(JNIEnv*, jobject) {
    engine().sleepIdle();
}

JNIEXPORT void JNICALL
Java_com_matrixsinergy_app_engine_NativeEngine_nativeUnloadCold(JNIEnv*, jobject) {
    engine().unloadCold();
}

JNIEXPORT jint JNICALL
Java_com_matrixsinergy_app_engine_NativeEngine_nativeGetState(JNIEnv*, jobject) {
    return static_cast<jint>(engine().state());
}

} // extern "C"
