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

JNIEXPORT void JNICALL
Java_com_matrixsinergy_app_engine_NativeEngine_nativeInit(
        JNIEnv* env, jobject, jstring jBackendDir) {
    const char* raw = jBackendDir ? env->GetStringUTFChars(jBackendDir, nullptr) : nullptr;
    std::string dir = raw ? raw : "";
    if (raw) env->ReleaseStringUTFChars(jBackendDir, raw);
    engine().initBackends(dir);
}

JNIEXPORT jstring JNICALL
Java_com_matrixsinergy_app_engine_NativeEngine_nativeGetTopology(JNIEnv* env, jobject) {
    return env->NewStringUTF(engine().acceleratorsSummary().c_str());
}

JNIEXPORT jboolean JNICALL
Java_com_matrixsinergy_app_engine_NativeEngine_nativeHasGpu(JNIEnv*, jobject) {
    return engine().hasGpuBackend() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jstring JNICALL
Java_com_matrixsinergy_app_engine_NativeEngine_nativeLoadFromFd(
        JNIEnv* env, jobject, jint fd, jint nCtx, jint nBatch, jint nUbatch,
        jboolean useVulkan, jint gpuLayers, jfloat temperature) {
    matrix::EngineConfig cfg;
    cfg.n_ctx = nCtx;
    cfg.n_batch = nBatch;
    cfg.n_ubatch = nUbatch;
    cfg.use_vulkan = (useVulkan == JNI_TRUE);
    cfg.gpu_layers = gpuLayers;
    cfg.temperature = temperature;

    std::string err;
    if (!engine().loadFromFd(static_cast<int>(fd), true, cfg, &err)) {
        return env->NewStringUTF(("ERROR:" + err).c_str());
    }
    const auto& p = engine().modelInfo();
    std::string ok = "OK:" + p.entry_name + "|" + std::to_string(p.data_size) +
                     "|" + std::to_string(p.tensor_count) +
                     "|" + (engine().isUsingGpu() ? "1" : "0");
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
    jmethodID mDone = env->GetMethodID(cls, "onComplete", "(DDIIIDZZ)V");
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
                            m.cached_tokens, m.generated_tokens,
                            m.tokens_per_sec,
                            m.cancelled ? JNI_TRUE : JNI_FALSE,
                            m.used_gpu ? JNI_TRUE : JNI_FALSE);
    };
    cb.on_error = [&](const std::string& e) {
        jstring s = env->NewStringUTF(e.c_str());
        env->CallVoidMethod(callback, mErr, s);
        env->DeleteLocalRef(s);
    };

    engine().generateStream(prompt, cb);
}

JNIEXPORT void JNICALL
Java_com_matrixsinergy_app_engine_NativeEngine_nativeClearHistory(JNIEnv*, jobject) {
    engine().clearHistory();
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
