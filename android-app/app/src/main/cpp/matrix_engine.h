#pragma once

#include "cpu_topology.h"
#include "universal_loader.h"

#include <atomic>
#include <cstdio>
#include <cstdint>
#include <functional>
#include <mutex>
#include <string>
#include <utility>
#include <vector>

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
    int32_t n_ctx = 4096;
    int32_t n_batch = 512;
    int32_t n_ubatch = 128;
    int32_t max_tokens = 1024;
    int32_t threads_override = 0; // 0 = auto big.LITTLE
    int32_t top_k = 40;
    float top_p = 0.90f;
    float repeat_penalty = 1.10f;
    float temperature = 0.25f;
    bool flash_attn = true;
    bool repack_weights = false;  // Zero-copy Asset (--no-repack)
    int32_t gpu_layers = 0;       // 0=CPU, 10=GPU Ligero, 18=GPU Medio, 99=GPU Total
    bool enable_thinking = true;  // Permite razonamiento <think> o lo suprime (/no_think)
    std::string kv_type = "q4_0"; // q4_0 para minima RAM incluso en 16K-32K ctx
    std::string system_prompt = "Eres MatrixSinergy, un asistente claro, preciso y conciso en espanol.";
};

struct GenerationMetrics {
    double ttft_ms = 0.0;
    double total_ms = 0.0;
    int32_t prompt_tokens = 0;
    int32_t cached_tokens = 0;
    int32_t generated_tokens = 0;
    double tokens_per_sec = 0.0;
    bool cancelled = false;
    bool used_gpu = false;
};

struct StreamCallbacks {
    std::function<void(const std::string&)> on_thinking;
    std::function<void(const std::string&)> on_content;
    // stage: 0 = prefill (done/total prompt tokens), 1 = generating (done tokens, live tps)
    std::function<void(int32_t stage, int32_t done, int32_t total, double tps)> on_progress;
    std::function<void(const GenerationMetrics&)> on_complete;
    std::function<void(const std::string&)> on_error;
};

using LoadProgressCallback = std::function<void(float progress, const std::string& stage)>;

class MatrixEngine {
public:
    MatrixEngine();
    ~MatrixEngine();

    // Carga el backend CPU ARM64 de mayor puntaje (best_score) y opcionalmente Vulkan GPU
    void initBackends(const std::string& backend_dir, bool allow_gpu = false);
    bool enableGpuBackend();

    bool loadFromFd(
        int fd,
        bool take_ownership,
        const EngineConfig& cfg,
        const LoadProgressCallback& on_progress = nullptr,
        std::string* out_err = nullptr);

    void updateRuntimeConfig(
        float temperature,
        float top_p,
        int32_t top_k,
        float repeat_penalty,
        int32_t max_tokens,
        bool enable_thinking,
        const std::string& system_prompt);

    bool generateStream(const std::string& prompt, const StreamCallbacks& cb);
    void clearHistory();
    void setHistory(const std::vector<std::pair<std::string, std::string>>& hist);
    void cancelGeneration();
    void sleepIdle();   // Nivel 1: libera llama_context (KV/buffers), mantiene mmap del modelo
    void unloadCold();  // Nivel 2: libera llama_model y cierra fd (~20 MB totales)

    EngineState state() const { return state_.load(std::memory_order_acquire); }
    const CpuTopologyInfo& topology() const { return topology_; }
    const ModelProbeResult& modelInfo() const { return probe_; }
    const EngineConfig& config() const { return config_; }
    bool hasGpuBackend() const { return has_gpu_backend_; }
    bool isUsingGpu() const { return active_gpu_layers_ > 0; }
    int32_t activeGpuLayers() const { return active_gpu_layers_; }
    int32_t modelTrainCtx() const { return model_train_ctx_; }
    std::string acceleratorsSummary() const;
    std::string gpuProbeStatus() const;

private:
#ifdef MATRIX_WITH_LLAMA
    bool ensureContextLocked(std::string* out_err);
    void freeContextLocked();
    void freeModelLocked();
    void refreshAcceleratorsLocked();

    FILE* model_fp_ = nullptr;
    llama_model* model_ = nullptr;
    llama_context* ctx_ = nullptr;
    ggml_threadpool* threadpool_gen_ = nullptr;
    ggml_threadpool* threadpool_batch_ = nullptr;
    void (*threadpool_free_fn_)(ggml_threadpool*) = nullptr;
    std::vector<int32_t> kv_tokens_;
#else
    MappedModel mapped_;
#endif
    CpuTopologyInfo topology_;
    EngineConfig config_;
    ModelProbeResult probe_{};
    std::vector<std::pair<std::string, std::string>> history_;
    bool backends_loaded_ = false;
    bool gpu_plugin_loaded_ = false;
    bool has_gpu_backend_ = false;
    bool gpu_probe_attempted_ = false;
    bool gpu_probe_passed_ = false;
    int32_t active_gpu_layers_ = 0;
    int32_t model_train_ctx_ = 8192;
    std::string backend_dir_;
    std::string accelerators_summary_;
    std::string gpu_probe_status_ = "No probado";
    std::atomic<EngineState> state_{EngineState::ColdUnloaded};
    std::atomic<bool> cancel_flag_{false};
    std::mutex mutex_;
    mutable std::mutex info_mutex_;
};

} // namespace matrix
