#pragma once

#include "cpu_topology.h"
#include "universal_loader.h"

#include <atomic>
#include <cstdio>
#include <cstdint>
#include <functional>
#include <mutex>
#include <string>

#ifdef MATRIX_WITH_LLAMA
struct llama_model;
struct llama_context;
struct ggml_threadpool;
#endif

namespace matrix {

enum class EngineState {
    ColdUnloaded = 0, // Nivel 2: modelo descargado (~20 MB)
    IdleSleeping = 1, // Nivel 1: modelo mmap montado, contexto/KV liberados
    ReadyActive  = 2, // Activo: contexto listo para inferencia
    Generating   = 3, // Generando tokens en streaming
};

struct EngineConfig {
    int32_t n_ctx = 8192;
    int32_t n_batch = 512;
    int32_t n_ubatch = 128;
    int32_t max_tokens = 1024;
    float temperature = 0.2f;
    bool flash_attn = true;
    bool use_vulkan = true;
    std::string kv_type = "q4_0";
};

struct GenerationMetrics {
    double ttft_ms = 0.0;
    double total_ms = 0.0;
    int32_t prompt_tokens = 0;
    int32_t generated_tokens = 0;
    double tokens_per_sec = 0.0;
    bool cancelled = false;
};

struct StreamCallbacks {
    std::function<void(const std::string&)> on_thinking;
    std::function<void(const std::string&)> on_content;
    std::function<void(const GenerationMetrics&)> on_complete;
    std::function<void(const std::string&)> on_error;
};

class MatrixEngine {
public:
    MatrixEngine();
    ~MatrixEngine();

    bool loadFromFd(int fd, bool take_ownership, const EngineConfig& cfg, std::string* out_err = nullptr);
    bool generateStream(const std::string& prompt, const StreamCallbacks& cb);
    void cancelGeneration();
    void sleepIdle();   // Nivel 1: libera llama_context (KV/buffers), mantiene mmap del modelo
    void unloadCold();  // Nivel 2: libera llama_model y cierra fd (~20 MB totales)

    EngineState state() const { return state_.load(std::memory_order_acquire); }
    const CpuTopologyInfo& topology() const { return topology_; }
    const ModelProbeResult& modelInfo() const { return probe_; }
    const EngineConfig& config() const { return config_; }

private:
#ifdef MATRIX_WITH_LLAMA
    bool ensureContextLocked(std::string* out_err);
    void freeContextLocked();
    void freeModelLocked();

    FILE* model_fp_ = nullptr;
    llama_model* model_ = nullptr;
    llama_context* ctx_ = nullptr;
    ggml_threadpool* threadpool_gen_ = nullptr;
    ggml_threadpool* threadpool_batch_ = nullptr;
#else
    MappedModel mapped_;
#endif
    CpuTopologyInfo topology_;
    EngineConfig config_;
    ModelProbeResult probe_{};
    std::atomic<EngineState> state_{EngineState::ColdUnloaded};
    std::atomic<bool> cancel_flag_{false};
    std::mutex mutex_;
};

} // namespace matrix
