#include <jni.h>
#include "matrix_engine.h"

#include <memory>
#include <string>
#include <utility>
#include <vector>

namespace {
std::unique_ptr<matrix::MatrixEngine> g_engine;

matrix::MatrixEngine& engine() {
    if (!g_engine) g_engine = std::make_unique<matrix::MatrixEngine>();
    return *g_engine;
}

std::string jstrToStd(JNIEnv* env, jstring js) {
    if (!js) return "";
    const char* raw = env->GetStringUTFChars(js, nullptr);
    std::string out = raw ? raw : "";
    if (raw) env->ReleaseStringUTFChars(js, raw);
    return out;
}
} // namespace

extern "C" {

JNIEXPORT void JNICALL
Java_com_matrixsinergy_app_engine_NativeEngine_nativeInit(
        JNIEnv* env, jobject, jstring jBackendDir, jboolean allowGpu) {
    engine().initBackends(jstrToStd(env, jBackendDir), allowGpu == JNI_TRUE);
}

JNIEXPORT jboolean JNICALL
Java_com_matrixsinergy_app_engine_NativeEngine_nativeHasGpu(JNIEnv*, jobject) {
    return engine().hasGpuBackend() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jstring JNICALL
Java_com_matrixsinergy_app_engine_NativeEngine_nativeGetTopology(JNIEnv* env, jobject) {
    return env->NewStringUTF(engine().acceleratorsSummary().c_str());
}

JNIEXPORT jstring JNICALL
Java_com_matrixsinergy_app_engine_NativeEngine_nativeGetGpuProbeStatus(JNIEnv* env, jobject) {
    return env->NewStringUTF(engine().gpuProbeStatus().c_str());
}

JNIEXPORT jstring JNICALL
Java_com_matrixsinergy_app_engine_NativeEngine_nativeLoadFromFd(
        JNIEnv* env, jobject,
        jint fd, jint nCtx, jint nBatch, jint nUbatch,
        jint threadsOverride, jint gpuLayers, jboolean repackWeights, jboolean enableThinking,
        jstring jKvType, jfloat temperature, jfloat topP, jint topK,
        jfloat repeatPenalty, jint maxTokens, jstring jSystemPrompt,
        jobject progressCb) {
    matrix::EngineConfig cfg;
    cfg.n_ctx = nCtx;
    cfg.n_batch = nBatch;
    cfg.n_ubatch = nUbatch;
    cfg.threads_override = threadsOverride;
    cfg.gpu_layers = gpuLayers;
    cfg.repack_weights = (repackWeights == JNI_TRUE);
    cfg.enable_thinking = (enableThinking == JNI_TRUE);
    cfg.kv_type = jstrToStd(env, jKvType);
    if (cfg.kv_type.empty()) cfg.kv_type = "q4_0";
    cfg.temperature = temperature;
    cfg.top_p = topP;
    cfg.top_k = topK;
    cfg.repeat_penalty = repeatPenalty;
    cfg.max_tokens = maxTokens;
    std::string sys = jstrToStd(env, jSystemPrompt);
    if (!sys.empty()) cfg.system_prompt = sys;

    jmethodID mProg = nullptr;
    if (progressCb) {
        jclass pcls = env->GetObjectClass(progressCb);
        mProg = env->GetMethodID(pcls, "onProgress", "(FLjava/lang/String;)V");
    }

    matrix::LoadProgressCallback on_prog = [&](float p, const std::string& stage) {
        if (!progressCb || !mProg) return;
        jstring s = env->NewStringUTF(stage.c_str());
        env->CallVoidMethod(progressCb, mProg, static_cast<jfloat>(p), s);
        env->DeleteLocalRef(s);
    };

    std::string err;
    if (!engine().loadFromFd(static_cast<int>(fd), true, cfg, on_prog, &err)) {
        return env->NewStringUTF(("ERROR:" + err).c_str());
    }
    const auto& p = engine().modelInfo();
    std::string ok = "OK:" + p.entry_name + "|" + std::to_string(p.data_size) +
                     "|" + std::to_string(p.tensor_count) +
                     "|" + std::to_string(p.gguf_version) +
                     "|" + std::to_string(static_cast<int>(p.format)) +
                     "|" + std::to_string(engine().activeGpuLayers()) +
                     "|" + std::to_string(engine().modelTrainCtx()) +
                     "|" + std::to_string(engine().config().n_ctx);
    return env->NewStringUTF(ok.c_str());
}

JNIEXPORT void JNICALL
Java_com_matrixsinergy_app_engine_NativeEngine_nativeUpdateRuntimeConfig(
        JNIEnv* env, jobject,
        jfloat temperature, jfloat topP, jint topK, jfloat repeatPenalty,
        jint maxTokens, jboolean enableThinking, jstring jSystemPrompt) {
    engine().updateRuntimeConfig(
        temperature, topP, topK, repeatPenalty, maxTokens,
        enableThinking == JNI_TRUE, jstrToStd(env, jSystemPrompt));
}

JNIEXPORT void JNICALL
Java_com_matrixsinergy_app_engine_NativeEngine_nativeGenerate(
        JNIEnv* env, jobject, jstring jPrompt, jobject callback) {
    std::string prompt = jstrToStd(env, jPrompt);

    jclass cls = env->GetObjectClass(callback);
    jmethodID mThink = env->GetMethodID(cls, "onThinkingBytes", "([B)V");
    jmethodID mContent = env->GetMethodID(cls, "onContentBytes", "([B)V");
    jmethodID mProg = env->GetMethodID(cls, "onProgress", "(IIID)V");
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
    cb.on_progress = [&](int32_t stage, int32_t done, int32_t total, double tps) {
        if (mProg) env->CallVoidMethod(callback, mProg, stage, done, total, tps);
    };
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
Java_com_matrixsinergy_app_engine_NativeEngine_nativeSetHistory(
        JNIEnv* env, jobject, jobjectArray jRoles, jobjectArray jContents) {
    std::vector<std::pair<std::string, std::string>> hist;
    if (jRoles && jContents) {
        jsize n = env->GetArrayLength(jRoles);
        jsize m = env->GetArrayLength(jContents);
        jsize count = n < m ? n : m;
        hist.reserve(static_cast<size_t>(count));
        for (jsize i = 0; i < count; ++i) {
            auto r = static_cast<jstring>(env->GetObjectArrayElement(jRoles, i));
            auto c = static_cast<jstring>(env->GetObjectArrayElement(jContents, i));
            hist.emplace_back(jstrToStd(env, r), jstrToStd(env, c));
            if (r) env->DeleteLocalRef(r);
            if (c) env->DeleteLocalRef(c);
        }
    }
    engine().setHistory(hist);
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
