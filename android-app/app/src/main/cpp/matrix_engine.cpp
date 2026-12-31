#include "matrix_engine.h"
#include "think_parser.h"

#include <algorithm>
#include <chrono>
#include <cstring>
#include <dirent.h>
#include <dlfcn.h>
#include <fcntl.h>
#include <sys/resource.h>
#include <sys/syscall.h>
#include <sys/wait.h>
#include <unistd.h>
#include <vector>

#ifdef __ANDROID__
#include <android/log.h>
#define MLOGI(...) __android_log_print(ANDROID_LOG_INFO, "MatrixEngine", __VA_ARGS__)
#define MLOGE(...) __android_log_print(ANDROID_LOG_ERROR, "MatrixEngine", __VA_ARGS__)
#else
#define MLOGI(...) ((void)0)
#define MLOGE(...) ((void)0)
#endif

#ifdef MATRIX_WITH_LLAMA
#include "llama.h"
#include "ggml-backend.h"
#include "ggml-cpu.h"
#endif

namespace matrix {

#ifdef MATRIX_WITH_LLAMA
namespace {

// Prueba aislada en subproceso hijo (fork) con timeout de 4s para verificar si el driver Vulkan
// de este dispositivo es estable. Si el driver (ej. Mali con bug) hace SIGSEGV o se cuelga,
// solo muere el subproceso hijo y la app Android NUNCA se cierra ni se congela.
bool probeVulkanSafeFork(const std::string& vk_path, std::string* out_reason) {
    if (::access(vk_path.c_str(), R_OK) != 0) {
        if (out_reason) *out_reason = "libggml-vulkan.so no disponible";
        return false;
    }
    pid_t pid = ::fork();
    if (pid < 0) {
        if (out_reason) *out_reason = "No se pudo aislar prueba GPU";
        return false;
    }
    if (pid == 0) {
        ::alarm(4);
        auto* reg = ggml_backend_load(vk_path.c_str());
        if (!reg) ::_exit(2);
        bool found_gpu = false;
        const size_t n = ggml_backend_dev_count();
        for (size_t i = 0; i < n; ++i) {
            auto* dev = ggml_backend_dev_get(i);
            if (!dev) continue;
            const auto t = ggml_backend_dev_type(dev);
            if (t == GGML_BACKEND_DEVICE_TYPE_GPU || t == GGML_BACKEND_DEVICE_TYPE_IGPU) {
                found_gpu = true;
                break;
            }
        }
        ::_exit(found_gpu ? 0 : 3);
    }

    int status = 0;
    const auto t0 = std::chrono::steady_clock::now();
    while (true) {
        pid_t r = ::waitpid(pid, &status, WNOHANG);
        if (r == pid) break;
        if (r < 0) {
            if (out_reason) *out_reason = "Error esperando prueba GPU";
            return false;
        }
        const auto ms = std::chrono::duration_cast<std::chrono::milliseconds>(
            std::chrono::steady_clock::now() - t0).count();
        if (ms > 4500) {
            ::kill(pid, SIGKILL);
            ::waitpid(pid, &status, 0);
            if (out_reason) *out_reason = "GPU Vulkan no respondió (timeout aislado 4s)";
            return false;
        }
        ::usleep(20000);
    }

    if (WIFEXITED(status) && WEXITSTATUS(status) == 0) {
        if (out_reason) *out_reason = "GPU Vulkan verificada OK";
        return true;
    }
    if (WIFSIGNALED(status)) {
        if (out_reason) {
            *out_reason = "Driver GPU incompatible en este dispositivo (señal " +
                          std::to_string(WTERMSIG(status)) + " aislada sin crash)";
        }
        return false;
    }
    if (out_reason) *out_reason = "Sin GPU Vulkan compatible detectada";
    return false;
}

bool g_llama_abort_cb(void* data) {
    auto* flag = static_cast<std::atomic<bool>*>(data);
    return flag != nullptr && flag->load(std::memory_order_acquire);
}

struct LoadProgressBridge {
    const LoadProgressCallback* cb = nullptr;
    std::atomic<bool>* cancel_flag = nullptr;
    float last_reported = -1.0f;
};

bool g_llama_progress_cb(float progress, void* user_data) {
    auto* b = static_cast<LoadProgressBridge*>(user_data);
    if (!b) return true;
    if (b->cancel_flag && b->cancel_flag->load(std::memory_order_acquire)) {
        return false; // Aborta la carga inmediatamente si el usuario cancelo
    }
    if (b->cb && *b->cb && (progress - b->last_reported >= 0.02f || progress >= 0.99f)) {
        b->last_reported = progress;
        const float scaled = 0.12f + std::clamp(progress, 0.0f, 1.0f) * 0.76f;
        char msg[64];
        std::snprintf(msg, sizeof(msg), "Mapeando tensores %d%%...", static_cast<int>(progress * 100.0f));
        (*b->cb)(scaled, msg);
    }
    return true;
}

ggml_type parseKvType(const std::string& s) {
    if (s == "q8_0") return GGML_TYPE_Q8_0;
    if (s == "f16")  return GGML_TYPE_F16;
    return GGML_TYPE_Q4_0;
}

std::string formatConversationPrompt(
        const llama_model* model,
        const EngineConfig& cfg,
        const std::vector<std::pair<std::string, std::string>>& history) {
    const char* tmpl = llama_model_chat_template(model, nullptr);
    std::string sys_text = cfg.system_prompt;
    if (!cfg.enable_thinking) {
        // Suprime razonamiento largo en modelos Qwen3/DeepSeek/etc. cuando Thinking=OFF
        sys_text += " Responde directamente sin mostrar razonamiento interno ni etiquetas <think>. /no_think";
    }

    if (!tmpl || !tmpl[0]) {
        std::string plain = "System: " + sys_text + "\n";
        for (const auto& [role, text] : history) {
            plain += role + ": " + text + "\n";
        }
        plain += "assistant: ";
        return plain;
    }

    std::vector<llama_chat_message> msgs;
    msgs.reserve(history.size() + 1);
    msgs.push_back({"system", sys_text.c_str()});
    for (const auto& [role, text] : history) {
        msgs.push_back({role.c_str(), text.c_str()});
    }

    int32_t needed = llama_chat_apply_template(
        tmpl, msgs.data(), msgs.size(), true, nullptr, 0);
    if (needed <= 0) {
        return history.empty() ? "" : history.back().second;
    }
    std::string out(static_cast<size_t>(needed) + 1, '\0');
    int32_t written = llama_chat_apply_template(
        tmpl, msgs.data(), msgs.size(), true, out.data(), static_cast<int32_t>(out.size()));
    if (written <= 0) {
        return history.empty() ? "" : history.back().second;
    }
    out.resize(static_cast<size_t>(written));
    return out;
}

} // namespace
#endif

MatrixEngine::MatrixEngine() : topology_(detectCpuTopology()) {
    accelerators_summary_ = "CPU: " + topology_.summary;
}

MatrixEngine::~MatrixEngine() {
    unloadCold();
}

void MatrixEngine::initBackends(const std::string& backend_dir, bool allow_gpu) {
    std::lock_guard<std::mutex> lock(mutex_);
    if (!backend_dir.empty()) backend_dir_ = backend_dir;
    if (backends_loaded_) {
        if (allow_gpu && !gpu_plugin_loaded_ && !gpu_probe_attempted_) {
#ifdef MATRIX_WITH_LLAMA
            gpu_probe_attempted_ = true;
            if (!backend_dir_.empty()) {
                const std::string vk_path = backend_dir_ + "/libggml-vulkan.so";
                std::string reason;
                if (probeVulkanSafeFork(vk_path, &reason)) {
                    if (ggml_backend_load(vk_path.c_str()) != nullptr) {
                        gpu_plugin_loaded_ = true;
                        gpu_probe_passed_ = true;
                        refreshAcceleratorsLocked();
                    }
                }
                std::lock_guard<std::mutex> il(info_mutex_);
                gpu_probe_status_ = reason;
                MLOGI("Sondeo GPU aislado: %s", reason.c_str());
            }
#endif
        }
        return;
    }
    backends_loaded_ = true;

#ifdef MATRIX_WITH_LLAMA
#ifdef __ANDROID__
    llama_log_set([](enum ggml_log_level level, const char* text, void*) {
        if (!text || !text[0]) return;
        if (level >= GGML_LOG_LEVEL_WARN) {
            __android_log_print(ANDROID_LOG_WARN, "MatrixLlama", "%s", text);
        }
    }, nullptr);
#endif
    // Evaluar ggml_backend_score() en cada libggml-cpu-*.so y cargar SOLO la mejor variante
    // (ej. armv8.2_2 DOTPROD+FP16 en TB350FU/TB321FU, armv8.0_1 en CAT S52).
    // Nunca carga libggml-vulkan.so a menos que allow_gpu == true.
    bool loaded_cpu = false;
    if (!backend_dir_.empty()) {
        int best_score = 0;
        std::string best_path;
        if (DIR* d = ::opendir(backend_dir_.c_str())) {
            while (struct dirent* ent = ::readdir(d)) {
                const std::string name = ent->d_name;
                if (name.rfind("libggml-cpu", 0) == 0 &&
                    name.size() > 3 && name.compare(name.size() - 3, 3, ".so") == 0) {
                    const std::string full = backend_dir_ + "/" + name;
                    void* h = ::dlopen(full.c_str(), RTLD_NOW | RTLD_LOCAL);
                    if (h) {
                        using ScoreFn = int (*)();
                        auto fn = reinterpret_cast<ScoreFn>(::dlsym(h, "ggml_backend_score"));
                        int s = fn ? fn() : 1;
                        if (s > best_score) {
                            best_score = s;
                            best_path = full;
                        }
                        ::dlclose(h);
                    }
                }
            }
            ::closedir(d);
        }
        if (!best_path.empty()) {
            if (ggml_backend_load(best_path.c_str()) != nullptr) {
                loaded_cpu = true;
                MLOGI("Mejor backend CPU cargado (score=%d): %s", best_score, best_path.c_str());
            }
        }
        if (allow_gpu && !gpu_probe_attempted_) {
            gpu_probe_attempted_ = true;
            const std::string vk_path = backend_dir_ + "/libggml-vulkan.so";
            std::string reason;
            if (probeVulkanSafeFork(vk_path, &reason)) {
                if (ggml_backend_load(vk_path.c_str()) != nullptr) {
                    gpu_plugin_loaded_ = true;
                    gpu_probe_passed_ = true;
                    MLOGI("Backend Vulkan GPU verificado y cargado");
                }
            } else {
                MLOGE("GPU Vulkan descartada de forma segura: %s", reason.c_str());
            }
            std::lock_guard<std::mutex> il(info_mutex_);
            gpu_probe_status_ = reason;
        }
    }
    if (!loaded_cpu) {
        ggml_backend_load_all();
    }
    llama_backend_init();
    refreshAcceleratorsLocked();
    MLOGI("Aceleradores activos: %s", accelerators_summary_.c_str());
#else
    (void)allow_gpu;
#endif
}

bool MatrixEngine::enableGpuBackend() {
    initBackends(backend_dir_, true);
    return has_gpu_backend_;
}

#ifdef MATRIX_WITH_LLAMA
void MatrixEngine::refreshAcceleratorsLocked() {
    has_gpu_backend_ = false;
    std::string gpus;
    std::string cpus;
    const size_t n = ggml_backend_dev_count();
    for (size_t i = 0; i < n; ++i) {
        ggml_backend_dev_t dev = ggml_backend_dev_get(i);
        if (!dev) continue;
        const auto type = ggml_backend_dev_type(dev);
        const char* desc = ggml_backend_dev_description(dev);
        const char* name = ggml_backend_dev_name(dev);
        std::string item = (desc && desc[0]) ? desc : (name ? name : "dev");
        if (type == GGML_BACKEND_DEVICE_TYPE_GPU || type == GGML_BACKEND_DEVICE_TYPE_IGPU) {
            has_gpu_backend_ = true;
            if (!gpus.empty()) gpus += ", ";
            gpus += item;
        } else if (type == GGML_BACKEND_DEVICE_TYPE_CPU) {
            if (!cpus.empty()) cpus += ", ";
            cpus += item;
        }
    }
    std::string summary;
    if (!gpus.empty()) {
        summary = "GPU: " + gpus + " | CPU: " + topology_.summary;
    } else {
        summary = "CPU (" + (cpus.empty() ? "ARM64 NEON" : cpus) + ") | " + topology_.summary;
    }
    std::lock_guard<std::mutex> il(info_mutex_);
    accelerators_summary_ = std::move(summary);
}

std::string MatrixEngine::acceleratorsSummary() const {
    std::lock_guard<std::mutex> il(info_mutex_);
    return accelerators_summary_;
}

std::string MatrixEngine::gpuProbeStatus() const {
    std::lock_guard<std::mutex> il(info_mutex_);
    return gpu_probe_status_;
}

void MatrixEngine::freeContextLocked() {
    kv_tokens_.clear();
    if (ctx_ != nullptr) {
        llama_detach_threadpool(ctx_);
        llama_free(ctx_);
        ctx_ = nullptr;
    }
    if (threadpool_free_fn_ != nullptr) {
        if (threadpool_gen_ != nullptr) {
            threadpool_free_fn_(threadpool_gen_);
            threadpool_gen_ = nullptr;
        }
        if (threadpool_batch_ != nullptr) {
            threadpool_free_fn_(threadpool_batch_);
            threadpool_batch_ = nullptr;
        }
    } else {
        threadpool_gen_ = nullptr;
        threadpool_batch_ = nullptr;
    }
}

void MatrixEngine::freeModelLocked() {
    freeContextLocked();
    history_.clear();
    if (model_ != nullptr) {
        llama_model_free(model_);
        model_ = nullptr;
    }
    if (model_fp_ != nullptr) {
        std::fclose(model_fp_);
        model_fp_ = nullptr;
    }
}

bool MatrixEngine::ensureContextLocked(std::string* out_err) {
    if (ctx_ != nullptr) return true;
    if (model_ == nullptr) {
        if (out_err) *out_err = "Modelo no cargado";
        return false;
    }

    const int32_t gen_t = config_.threads_override > 0
        ? std::min(config_.threads_override, topology_.total_cores)
        : topology_.recommended_gen_threads;
    const int32_t batch_t = std::max(gen_t, topology_.recommended_batch_threads);

    auto initWith = [&](ggml_type kv_t, llama_flash_attn_type fa_t) -> llama_context* {
        llama_context_params cparams = llama_context_default_params();
        cparams.n_ctx = static_cast<uint32_t>(config_.n_ctx);
        cparams.n_batch = static_cast<uint32_t>(config_.n_batch);
        cparams.n_ubatch = static_cast<uint32_t>(config_.n_ubatch);
        cparams.n_seq_max = 1;
        cparams.n_threads = gen_t;
        cparams.n_threads_batch = batch_t;
        cparams.flash_attn_type = fa_t;
        cparams.type_k = kv_t;
        cparams.type_v = kv_t;
        cparams.abort_callback = g_llama_abort_cb;
        cparams.abort_callback_data = &cancel_flag_;
        cparams.no_perf = true;
        cparams.kv_unified = true;
        // En modo hibrido (10-18 capas) mantenemos KV en CPU para no saturar SurfaceFlinger/UI Android
        cparams.offload_kqv = (active_gpu_layers_ >= 99);
        return llama_init_from_model(model_, cparams);
    };

    const ggml_type req_kv = parseKvType(config_.kv_type);
    const llama_flash_attn_type req_fa = config_.flash_attn
        ? LLAMA_FLASH_ATTN_TYPE_ENABLED
        : LLAMA_FLASH_ATTN_TYPE_DISABLED;

    ctx_ = initWith(req_kv, req_fa);
    // Fallback automatico para arquitecturas/cuantizaciones que no admiten KV q4_0 o flash_attn estricto
    if (ctx_ == nullptr && (req_kv != GGML_TYPE_F16 || req_fa != LLAMA_FLASH_ATTN_TYPE_AUTO)) {
        MLOGE("Contexto con KV %s fallo; reintentando con KV F16 + flash_attn AUTO...", config_.kv_type.c_str());
        ctx_ = initWith(GGML_TYPE_F16, LLAMA_FLASH_ATTN_TYPE_AUTO);
    }
    if (ctx_ == nullptr) {
        if (out_err) *out_err = "llama_init_from_model fallo (RAM insuficiente para este contexto)";
        return false;
    }

    if (auto* cpu_dev = ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_CPU)) {
        auto* reg = ggml_backend_dev_backend_reg(cpu_dev);
        auto* new_fn = reinterpret_cast<ggml_threadpool* (*)(ggml_threadpool_params*)>(
            ggml_backend_reg_get_proc_address(reg, "ggml_threadpool_new"));
        threadpool_free_fn_ = reinterpret_cast<void (*)(ggml_threadpool*)>(
            ggml_backend_reg_get_proc_address(reg, "ggml_threadpool_free"));
        if (new_fn && threadpool_free_fn_) {
            auto tp_gen = ggml_threadpool_params_default(gen_t);
            tp_gen.poll = 0;
            tp_gen.paused = true;
            if (config_.threads_override == 0 && topology_.gen_cpu_mask != 0) {
                for (int i = 0; i < 64 && i < GGML_MAX_N_THREADS; ++i) {
                    tp_gen.cpumask[i] = ((topology_.gen_cpu_mask >> i) & 1ULL) != 0;
                }
            }
            auto tp_batch = ggml_threadpool_params_default(batch_t);
            tp_batch.poll = 0;
            if (config_.threads_override == 0 && topology_.batch_cpu_mask != 0) {
                for (int i = 0; i < 64 && i < GGML_MAX_N_THREADS; ++i) {
                    tp_batch.cpumask[i] = ((topology_.batch_cpu_mask >> i) & 1ULL) != 0;
                }
            }
            threadpool_batch_ = new_fn(&tp_batch);
            threadpool_gen_ = new_fn(&tp_gen);
            if (threadpool_gen_ && threadpool_batch_) {
                llama_attach_threadpool(ctx_, threadpool_gen_, threadpool_batch_);
            }
        }
    }
    kv_tokens_.clear();
    MLOGI("Contexto listo: ctx=%d ubatch=%d gen_t=%d batch_t=%d repack=%d",
          config_.n_ctx, config_.n_ubatch, gen_t, batch_t, config_.repack_weights ? 1 : 0);
    return true;
}
#endif

bool MatrixEngine::loadFromFd(
        int fd,
        bool take_ownership,
        const EngineConfig& cfg,
        const LoadProgressCallback& on_progress,
        std::string* out_err) {
    if (!backends_loaded_) {
        initBackends("", cfg.gpu_layers > 0);
    } else if (cfg.gpu_layers > 0 && !gpu_plugin_loaded_) {
        enableGpuBackend();
    }

    std::lock_guard<std::mutex> lock(mutex_);
    cancel_flag_.store(false, std::memory_order_release);

    if (on_progress) on_progress(0.05f, "Inspeccionando cabecera GGUF / Asset Pack...");

#ifdef MATRIX_WITH_LLAMA
    freeModelLocked();
    state_.store(EngineState::ColdUnloaded, std::memory_order_release);

    ModelProbeResult p = probeModelFd(fd);
    if (!p.ok) {
        if (out_err) *out_err = p.error;
        if (take_ownership && fd >= 0) ::close(fd);
        return false;
    }

    if (on_progress) on_progress(0.10f, "Preparando streaming zero-copy...");

    int use_fd = take_ownership ? fd : ::dup(fd);
    if (use_fd < 0) {
        if (out_err) *out_err = "No se pudo duplicar el descriptor de archivo";
        return false;
    }

    FILE* fp = ::fdopen(use_fd, "rb");
    if (!fp) {
        ::close(use_fd);
        if (out_err) *out_err = "fdopen fallo sobre el descriptor del modelo";
        return false;
    }

    // Streaming secuencial por capas: permite al kernel Linux hacer prefetch de la capa N+1
    // mientras la CPU calcula la capa N (elimina micro-frenos por page faults de 4KB).
#ifdef POSIX_FADV_SEQUENTIAL
    ::posix_fadvise(use_fd, static_cast<off_t>(p.data_offset), static_cast<off_t>(p.data_size), POSIX_FADV_SEQUENTIAL);
#endif

    // Seleccion explicita de dispositivos: CPU puro por defecto, o Vulkan GPU hibrido/total
    ggml_backend_dev_t cpu_only_devs[2] = {
        ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_CPU),
        nullptr
    };

    LoadProgressBridge prog_bridge{&on_progress, &cancel_flag_, -1.0f};
    const int32_t req_gpu_layers = (cfg.gpu_layers > 0 && has_gpu_backend_) ? cfg.gpu_layers : 0;

    auto tryLoad = [&](int32_t n_gpu_layers) -> llama_model* {
        if (::fseeko(fp, static_cast<off_t>(p.data_offset), SEEK_SET) != 0) {
            return nullptr;
        }
        llama_model_params mparams = llama_model_default_params();
        mparams.devices = (n_gpu_layers > 0) ? nullptr : (cpu_only_devs[0] ? cpu_only_devs : nullptr);
        mparams.n_gpu_layers = n_gpu_layers;
        // Streaming bajo demanda estilo motor de videojuegos (mmap zero-copy + lazy tensors)
        mparams.load_mode = LLAMA_LOAD_MODE_MMAP;
        mparams.lazy_mode = LLAMA_LAZY_MODE_ON;
        mparams.check_tensors = false;
        // Zero-Copy puro (false) ahorra RAM maxima; Turbo NEON (true) reempaqueta Q4_0/Q4_K para +30-45% tok/s si sobra RAM
        mparams.use_extra_bufts = cfg.repack_weights;
        mparams.progress_callback = g_llama_progress_cb;
        mparams.progress_callback_user_data = &prog_bridge;
        return llama_model_load_from_file_ptr(fp, mparams);
    };

    int32_t chosen_gpu = req_gpu_layers;
    llama_model* m = tryLoad(req_gpu_layers);
    if (!m && req_gpu_layers > 0 && !cancel_flag_.load(std::memory_order_acquire)) {
        MLOGE("Carga en GPU Vulkan (%d capas) fallo; reintentando en CPU...", req_gpu_layers);
        chosen_gpu = 0;
        prog_bridge.last_reported = -1.0f;
        m = tryLoad(0);
    }

    if (!m) {
        std::fclose(fp);
        if (cancel_flag_.load(std::memory_order_acquire)) {
            if (out_err) *out_err = "Carga cancelada por el usuario";
        } else {
            if (out_err) *out_err = "No se pudo cargar este GGUF (arquitectura no soportada o RAM insuficiente)";
        }
        return false;
    }

    model_fp_ = fp;
    model_ = m;
    probe_ = std::move(p);
    config_ = cfg;
    active_gpu_layers_ = chosen_gpu;
    model_train_ctx_ = llama_model_n_ctx_train(m);
    if (model_train_ctx_ <= 0) model_train_ctx_ = 8192;
    if (config_.n_ctx > model_train_ctx_) {
        config_.n_ctx = model_train_ctx_;
    }

    if (on_progress) on_progress(0.92f, "Inicializando KV-cache y threadpool big.LITTLE...");
    if (!ensureContextLocked(out_err)) {
        freeModelLocked();
        return false;
    }

    if (on_progress) on_progress(1.0f, "Modelo listo");
    cancel_flag_.store(false, std::memory_order_release);
    state_.store(EngineState::ReadyActive, std::memory_order_release);
    return true;
#else
    mapped_.unmap();
    state_.store(EngineState::ColdUnloaded, std::memory_order_release);

    ModelProbeResult p;
    if (!mapped_.mapFromFd(fd, take_ownership, &p)) {
        if (out_err) *out_err = p.error;
        return false;
    }
    probe_ = std::move(p);
    config_ = cfg;
    history_.clear();
    if (on_progress) on_progress(1.0f, "Modelo listo");
    cancel_flag_.store(false, std::memory_order_release);
    state_.store(EngineState::ReadyActive, std::memory_order_release);
    return true;
#endif
}

void MatrixEngine::updateRuntimeConfig(
        float temperature,
        float top_p,
        int32_t top_k,
        float repeat_penalty,
        int32_t max_tokens,
        bool enable_thinking,
        const std::string& system_prompt) {
    // Nunca bloquea el hilo principal/UI si el motor esta generando en segundo plano
    std::unique_lock<std::mutex> lock(mutex_, std::try_to_lock);
    if (!lock.owns_lock()) return;
    config_.temperature = temperature;
    config_.top_p = top_p;
    config_.top_k = top_k;
    config_.repeat_penalty = repeat_penalty;
    config_.max_tokens = max_tokens;
    config_.enable_thinking = enable_thinking;
    if (!system_prompt.empty()) {
        config_.system_prompt = system_prompt;
    }
}

void MatrixEngine::clearHistory() {
    std::lock_guard<std::mutex> lock(mutex_);
    history_.clear();
#ifdef MATRIX_WITH_LLAMA
    kv_tokens_.clear();
    if (ctx_ != nullptr) {
        llama_memory_clear(llama_get_memory(ctx_), true);
    }
#endif
}

void MatrixEngine::setHistory(const std::vector<std::pair<std::string, std::string>>& hist) {
    std::lock_guard<std::mutex> lock(mutex_);
    history_ = hist;
#ifdef MATRIX_WITH_LLAMA
    kv_tokens_.clear();
    if (ctx_ != nullptr) {
        llama_memory_clear(llama_get_memory(ctx_), true);
    }
#endif
}

bool MatrixEngine::generateStream(const std::string& prompt, const StreamCallbacks& cb) {
    // Prioridad amigable con el Main Thread de Android (evita ANR/congelamiento en tareas pesadas en TB350FU)
#ifdef __ANDROID__
    ::setpriority(PRIO_PROCESS, static_cast<id_t>(::gettid()), 5);
#endif
    std::lock_guard<std::mutex> lock(mutex_);

    cancel_flag_.store(false, std::memory_order_release);

    const auto t0 = std::chrono::steady_clock::now();
    bool got_first = false;
    double ttft_ms = 0.0;
    int32_t prompt_tokens = 0;
    int32_t cached_tokens = 0;
    int32_t gen_tokens = 0;
    std::string assistant_content;

    ThinkStreamParser parser(
        [&](const std::string& t) {
            if (!got_first) {
                got_first = true;
                ttft_ms = std::chrono::duration<double, std::milli>(
                    std::chrono::steady_clock::now() - t0).count();
            }
            if (config_.enable_thinking && cb.on_thinking) {
                cb.on_thinking(t);
            }
        },
        [&](const std::string& c) {
            if (!got_first) {
                got_first = true;
                ttft_ms = std::chrono::duration<double, std::milli>(
                    std::chrono::steady_clock::now() - t0).count();
            }
            assistant_content += c;
            if (cb.on_content) cb.on_content(c);
        }
    );

#ifdef MATRIX_WITH_LLAMA
    if (model_ == nullptr) {
        if (cb.on_error) cb.on_error("Ningun modelo montado en memoria");
        return false;
    }
    std::string ctx_err;
    if (!ensureContextLocked(&ctx_err)) {
        if (cb.on_error) cb.on_error(ctx_err);
        return false;
    }

    state_.store(EngineState::Generating, std::memory_order_release);
    history_.push_back({"user", prompt});

    const llama_vocab* vocab = llama_model_get_vocab(model_);
    const bool add_bos = llama_vocab_get_add_bos(vocab);

    std::vector<llama_token> tokens;
    while (true) {
        const std::string formatted = formatConversationPrompt(model_, config_, history_);
        int32_t n_tok = -llama_tokenize(
            vocab, formatted.c_str(), static_cast<int32_t>(formatted.size()),
            nullptr, 0, add_bos, true);
        if (n_tok <= 0) {
            history_.pop_back();
            state_.store(EngineState::ReadyActive, std::memory_order_release);
            if (cb.on_error) cb.on_error("Error tokenizando el prompt");
            return false;
        }
        if (n_tok > (config_.n_ctx * 8) / 10 && history_.size() > 2) {
            history_.erase(history_.begin(), history_.begin() + 2);
            continue;
        }
        tokens.resize(static_cast<size_t>(n_tok));
        if (llama_tokenize(vocab, formatted.c_str(), static_cast<int32_t>(formatted.size()),
                           tokens.data(), n_tok, add_bos, true) < 0) {
            history_.pop_back();
            state_.store(EngineState::ReadyActive, std::memory_order_release);
            if (cb.on_error) cb.on_error("Error en llama_tokenize");
            return false;
        }
        break;
    }

    const int32_t n_tok = static_cast<int32_t>(tokens.size());
    prompt_tokens = n_tok;

    // Reutilizacion real del KV-cache por prefijo comun (LCP)
    size_t common = 0;
    const size_t min_len = std::min(kv_tokens_.size(), tokens.size());
    while (common < min_len && kv_tokens_[common] == tokens[common]) {
        ++common;
    }
    if (common == tokens.size() && common > 0) {
        --common;
    }

    if (common < kv_tokens_.size()) {
        if (!llama_memory_seq_rm(llama_get_memory(ctx_), 0, static_cast<llama_pos>(common), -1)) {
            llama_memory_clear(llama_get_memory(ctx_), true);
            common = 0;
        }
        kv_tokens_.resize(common);
    }
    cached_tokens = static_cast<int32_t>(common);

    const int32_t chunk_sz = std::max(1, config_.n_ubatch);
    bool decode_ok = true;
    const auto t_prefill = std::chrono::steady_clock::now();
    if (cb.on_progress) {
        cb.on_progress(0, cached_tokens, n_tok, 0.0);
    }
    for (int32_t i = cached_tokens; i < n_tok; i += chunk_sz) {
        if (cancel_flag_.load(std::memory_order_acquire)) {
            decode_ok = false;
            break;
        }
        const int32_t n_cur = std::min(chunk_sz, n_tok - i);
        llama_batch batch = llama_batch_get_one(tokens.data() + i, n_cur);
        if (llama_decode(ctx_, batch) != 0) {
            decode_ok = false;
            break;
        }
        kv_tokens_.insert(kv_tokens_.end(), tokens.begin() + i, tokens.begin() + i + n_cur);
        if (cb.on_progress) {
            const int32_t done_p = i + n_cur;
            const double p_ms = std::max(1.0, std::chrono::duration<double, std::milli>(
                std::chrono::steady_clock::now() - t_prefill).count());
            const double p_tps = (done_p - cached_tokens) * 1000.0 / p_ms;
            cb.on_progress(0, done_p, n_tok, p_tps);
        }
    }

    if (decode_ok && !cancel_flag_.load(std::memory_order_acquire)) {
        auto sparams = llama_sampler_chain_default_params();
        llama_sampler* smpl = llama_sampler_chain_init(sparams);
        if (config_.repeat_penalty > 1.01f) {
            llama_sampler_chain_add(
                smpl,
                llama_sampler_init_penalties(
                    llama_vocab_n_tokens(vocab), 64, config_.repeat_penalty, 0.0f, 0.0f));
        }
        llama_sampler_chain_add(smpl, llama_sampler_init_top_k(std::max(1, config_.top_k)));
        llama_sampler_chain_add(smpl, llama_sampler_init_top_p(std::clamp(config_.top_p, 0.05f, 1.0f), 1));
        if (config_.temperature <= 0.01f) {
            llama_sampler_chain_add(smpl, llama_sampler_init_greedy());
        } else {
            llama_sampler_chain_add(smpl, llama_sampler_init_temp(config_.temperature));
            llama_sampler_chain_add(smpl, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));
        }

        char piece_buf[256];
        const int32_t max_gen = std::min(
            std::max(1, config_.max_tokens),
            std::max(1, config_.n_ctx - static_cast<int32_t>(kv_tokens_.size()) - 4));

        for (int32_t step = 0; step < max_gen; ++step) {
            if (cancel_flag_.load(std::memory_order_acquire)) break;
            const llama_token tok = llama_sampler_sample(smpl, ctx_, -1);
            if (llama_vocab_is_eog(vocab, tok)) break;

            int32_t n_ch = llama_token_to_piece(vocab, tok, piece_buf, sizeof(piece_buf), 0, true);
            if (n_ch > 0) {
                parser.feedContent(std::string(piece_buf, static_cast<size_t>(n_ch)));
            }
            ++gen_tokens;
            if (cb.on_progress && (gen_tokens == 1 || (gen_tokens % 4) == 0)) {
                const double elapsed = std::max(1.0, std::chrono::duration<double, std::milli>(
                    std::chrono::steady_clock::now() - t0).count() - ttft_ms);
                cb.on_progress(1, gen_tokens, max_gen, gen_tokens * 1000.0 / elapsed);
            }

            llama_token next = tok;
            llama_batch next_batch = llama_batch_get_one(&next, 1);
            if (llama_decode(ctx_, next_batch) != 0) {
                break;
            }
            kv_tokens_.push_back(tok);
        }
        llama_sampler_free(smpl);
    }
    parser.flush();

    if (!assistant_content.empty()) {
        history_.push_back({"assistant", assistant_content});
    } else if (cancel_flag_.load(std::memory_order_acquire) && !history_.empty()) {
        history_.pop_back();
    }
#else
    if (!mapped_.isMapped()) {
        if (cb.on_error) cb.on_error("Ningun modelo montado en memoria");
        return false;
    }
    state_.store(EngineState::Generating, std::memory_order_release);
    prompt_tokens = static_cast<int32_t>(prompt.size() / 4 + 1);
    const std::string demo_chunks[] = {
        "<thi", "nk>Modelo zero-copy montado (", probe_.entry_name, ").</thi", "nk>\n",
        "Motor nativo MatrixSinergy listo. Recibido: ", prompt
    };
    for (const auto& ch : demo_chunks) {
        if (cancel_flag_.load(std::memory_order_acquire)) break;
        parser.feedContent(ch);
        ++gen_tokens;
    }
    parser.flush();
#endif

    const double total_ms = std::chrono::duration<double, std::milli>(
        std::chrono::steady_clock::now() - t0).count();
    const double gen_ms = std::max(1.0, total_ms - ttft_ms);

    GenerationMetrics m;
    m.ttft_ms = ttft_ms;
    m.total_ms = total_ms;
    m.prompt_tokens = prompt_tokens;
    m.cached_tokens = cached_tokens;
    m.generated_tokens = gen_tokens;
    m.tokens_per_sec = gen_tokens > 0 ? (gen_tokens * 1000.0 / gen_ms) : 0.0;
    m.cancelled = cancel_flag_.load(std::memory_order_acquire);
    m.used_gpu = (active_gpu_layers_ > 0);

    state_.store(EngineState::ReadyActive, std::memory_order_release);
    if (cb.on_complete) cb.on_complete(m);
    return !m.cancelled;
}

void MatrixEngine::cancelGeneration() {
    cancel_flag_.store(true, std::memory_order_release);
}

void MatrixEngine::sleepIdle() {
    std::lock_guard<std::mutex> lock(mutex_);
    cancel_flag_.store(true, std::memory_order_release);
#ifdef MATRIX_WITH_LLAMA
    freeContextLocked();
    if (model_fp_ != nullptr) {
#ifdef POSIX_FADV_DONTNEED
        ::posix_fadvise(fileno(model_fp_), static_cast<off_t>(probe_.data_offset),
                        static_cast<off_t>(probe_.data_size), POSIX_FADV_DONTNEED);
#endif
    }
    if (model_ != nullptr) {
        state_.store(EngineState::IdleSleeping, std::memory_order_release);
    }
#else
    if (mapped_.isMapped()) {
        state_.store(EngineState::IdleSleeping, std::memory_order_release);
    }
#endif
}

void MatrixEngine::unloadCold() {
    std::lock_guard<std::mutex> lock(mutex_);
    cancel_flag_.store(true, std::memory_order_release);
#ifdef MATRIX_WITH_LLAMA
    freeModelLocked();
#else
    mapped_.unmap();
#endif
    state_.store(EngineState::ColdUnloaded, std::memory_order_release);
}

} // namespace matrix
