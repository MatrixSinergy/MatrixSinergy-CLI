#include "matrix_engine.h"
#include "think_parser.h"

#include <algorithm>
#include <chrono>
#include <cstring>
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

bool g_llama_abort_cb(void* data) {
    auto* flag = static_cast<std::atomic<bool>*>(data);
    return flag != nullptr && flag->load(std::memory_order_acquire);
}

ggml_type parseKvType(const std::string& s) {
    if (s == "q8_0") return GGML_TYPE_Q8_0;
    if (s == "f16")  return GGML_TYPE_F16;
    return GGML_TYPE_Q4_0;
}

std::string formatConversationPrompt(
        const llama_model* model,
        const std::vector<std::pair<std::string, std::string>>& history) {
    const char* tmpl = llama_model_chat_template(model, nullptr);
    if (!tmpl || !tmpl[0]) {
        std::string plain;
        for (const auto& [role, text] : history) {
            plain += role + ": " + text + "\n";
        }
        plain += "assistant: ";
        return plain;
    }

    std::vector<llama_chat_message> msgs;
    msgs.reserve(history.size() + 1);
    msgs.push_back({"system", "Eres MatrixSinergy, un asistente claro, preciso y conciso en espanol."});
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

void MatrixEngine::initBackends(const std::string& backend_dir) {
    std::lock_guard<std::mutex> lock(mutex_);
    if (backends_loaded_) return;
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
    if (!backend_dir.empty()) {
        MLOGI("Cargando backends ggml desde: %s", backend_dir.c_str());
        ggml_backend_load_all_from_path(backend_dir.c_str());
    } else {
        ggml_backend_load_all();
    }
    llama_backend_init();
    refreshAcceleratorsLocked();
    MLOGI("Aceleradores detectados: %s", accelerators_summary_.c_str());
#else
    (void)backend_dir;
#endif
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
        const char* name = ggml_backend_dev_name(dev);
        const char* desc = ggml_backend_dev_description(dev);
        std::string item = std::string(name ? name : "dev") +
                           (desc && desc[0] ? (" (" + std::string(desc) + ")") : "");
        if (type == GGML_BACKEND_DEVICE_TYPE_GPU || type == GGML_BACKEND_DEVICE_TYPE_IGPU) {
            has_gpu_backend_ = true;
            if (!gpus.empty()) gpus += ", ";
            gpus += item;
        } else if (type == GGML_BACKEND_DEVICE_TYPE_CPU) {
            if (!cpus.empty()) cpus += ", ";
            cpus += item;
        }
    }
    if (!gpus.empty()) {
        accelerators_summary_ = "GPU: " + gpus + " | CPU: " + topology_.summary;
    } else {
        accelerators_summary_ = "CPU (" + (cpus.empty() ? "NEON" : cpus) + "): " + topology_.summary;
    }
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
    active_gpu_layers_ = 0;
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

    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx = static_cast<uint32_t>(config_.n_ctx);
    cparams.n_batch = static_cast<uint32_t>(config_.n_batch);
    cparams.n_ubatch = static_cast<uint32_t>(config_.n_ubatch);
    cparams.n_seq_max = 1;
    cparams.n_threads = topology_.recommended_gen_threads;
    cparams.n_threads_batch = topology_.recommended_batch_threads;
    cparams.flash_attn_type = config_.flash_attn
        ? LLAMA_FLASH_ATTN_TYPE_ENABLED
        : LLAMA_FLASH_ATTN_TYPE_DISABLED;
    cparams.type_k = parseKvType(config_.kv_type);
    cparams.type_v = parseKvType(config_.kv_type);
    cparams.abort_callback = g_llama_abort_cb;
    cparams.abort_callback_data = &cancel_flag_;
    cparams.no_perf = true;
    cparams.offload_kqv = (active_gpu_layers_ > 0);

    ctx_ = llama_init_from_model(model_, cparams);
    if (ctx_ == nullptr) {
        if (out_err) *out_err = "llama_init_from_model fallo (RAM/ctx insuficiente)";
        return false;
    }

    if (auto* cpu_dev = ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_CPU)) {
        auto* reg = ggml_backend_dev_backend_reg(cpu_dev);
        auto* new_fn = reinterpret_cast<ggml_threadpool* (*)(ggml_threadpool_params*)>(
            ggml_backend_reg_get_proc_address(reg, "ggml_threadpool_new"));
        threadpool_free_fn_ = reinterpret_cast<void (*)(ggml_threadpool*)>(
            ggml_backend_reg_get_proc_address(reg, "ggml_threadpool_free"));
        if (new_fn && threadpool_free_fn_) {
            auto tp_gen = ggml_threadpool_params_default(topology_.recommended_gen_threads);
            tp_gen.poll = 0;
            tp_gen.paused = true;
            if (topology_.gen_cpu_mask != 0) {
                for (int i = 0; i < 64 && i < GGML_MAX_N_THREADS; ++i) {
                    tp_gen.cpumask[i] = ((topology_.gen_cpu_mask >> i) & 1ULL) != 0;
                }
            }
            auto tp_batch = ggml_threadpool_params_default(topology_.recommended_batch_threads);
            tp_batch.poll = 0;
            if (topology_.batch_cpu_mask != 0) {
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
    MLOGI("Contexto listo: ctx=%d ubatch=%d gpu_layers=%d %s",
          config_.n_ctx, config_.n_ubatch, active_gpu_layers_, topology_.summary.c_str());
    return true;
}
#endif

bool MatrixEngine::loadFromFd(int fd, bool take_ownership, const EngineConfig& cfg, std::string* out_err) {
    if (!backends_loaded_) {
        initBackends("");
    }

    std::lock_guard<std::mutex> lock(mutex_);
    cancel_flag_.store(true, std::memory_order_release);

#ifdef MATRIX_WITH_LLAMA
    freeModelLocked();
    state_.store(EngineState::ColdUnloaded, std::memory_order_release);

    ModelProbeResult p = probeModelFd(fd);
    if (!p.ok) {
        if (out_err) *out_err = p.error;
        if (take_ownership && fd >= 0) ::close(fd);
        return false;
    }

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

    auto tryLoad = [&](int32_t gpu_layers) -> llama_model* {
        if (::fseeko(fp, static_cast<off_t>(p.data_offset), SEEK_SET) != 0) {
            return nullptr;
        }
        llama_model_params mparams = llama_model_default_params();
        mparams.n_gpu_layers = gpu_layers;
        mparams.use_extra_bufts = false; // minima RAM privada (zero-copy mmap)
        return llama_model_load_from_file_ptr(fp, mparams);
    };

    const bool want_gpu = cfg.use_vulkan && has_gpu_backend_ && cfg.gpu_layers > 0;
    int32_t chosen_gpu = want_gpu ? cfg.gpu_layers : 0;
    llama_model* m = tryLoad(chosen_gpu);

    // Fallback automatico y seguro a CPU si Vulkan GPU falla o se queda sin VRAM
    if (!m && chosen_gpu > 0) {
        MLOGE("Carga con Vulkan GPU fallo; reintentando automaticamente en CPU...");
        chosen_gpu = 0;
        m = tryLoad(0);
    }

    if (!m) {
        std::fclose(fp);
        if (out_err) *out_err = "llama_model_load_from_file_ptr fallo";
        return false;
    }

    model_fp_ = fp;
    model_ = m;
    probe_ = std::move(p);
    config_ = cfg;
    active_gpu_layers_ = chosen_gpu;

    if (!ensureContextLocked(out_err)) {
        if (active_gpu_layers_ > 0) {
            // Reintentar contexto en modo solo CPU si fallo la reserva Vulkan
            MLOGE("Contexto Vulkan fallo; reintentando en CPU...");
            llama_model_free(model_);
            model_ = tryLoad(0);
            active_gpu_layers_ = 0;
            if (!model_ || !ensureContextLocked(out_err)) {
                freeModelLocked();
                return false;
            }
        } else {
            freeModelLocked();
            return false;
        }
    }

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
    cancel_flag_.store(false, std::memory_order_release);
    state_.store(EngineState::ReadyActive, std::memory_order_release);
    return true;
#endif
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

bool MatrixEngine::generateStream(const std::string& prompt, const StreamCallbacks& cb) {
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
            if (cb.on_thinking) cb.on_thinking(t);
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

    // Recortar turnos viejos si excedemos el 80% del contexto configurado
    std::vector<llama_token> tokens;
    while (true) {
        const std::string formatted = formatConversationPrompt(model_, history_);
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

    // Reutilizacion real del KV-cache por coincidencia de prefijo (LCP)
    size_t common = 0;
    const size_t min_len = std::min(kv_tokens_.size(), tokens.size());
    while (common < min_len && kv_tokens_[common] == tokens[common]) {
        ++common;
    }
    // Asegurar al menos 1 token para evaluar logits al final
    if (common == tokens.size() && common > 0) {
        --common;
    }

    if (common < kv_tokens_.size()) {
        // Si divergio del prefijo, limpiar KV desde la posicion comun (o limpiar si no soportado)
        if (!llama_memory_seq_rm(llama_get_memory(ctx_), 0, static_cast<llama_pos>(common), -1)) {
            llama_memory_clear(llama_get_memory(ctx_), true);
            common = 0;
        }
        kv_tokens_.resize(common);
    }
    cached_tokens = static_cast<int32_t>(common);

    // Evaluar solo los tokens nuevos en microbatches de n_ubatch (128)
    const int32_t chunk_sz = std::max(1, config_.n_ubatch);
    bool decode_ok = true;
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
    }

    if (decode_ok && !cancel_flag_.load(std::memory_order_acquire)) {
        auto sparams = llama_sampler_chain_default_params();
        llama_sampler* smpl = llama_sampler_chain_init(sparams);
        llama_sampler_chain_add(smpl, llama_sampler_init_top_k(40));
        llama_sampler_chain_add(smpl, llama_sampler_init_top_p(0.9f, 1));
        llama_sampler_chain_add(smpl, llama_sampler_init_temp(config_.temperature));
        llama_sampler_chain_add(smpl, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));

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
        "<thi", "nk>Modelo zero-copy montado (",
        probe_.entry_name, ", ",
        std::to_string(probe_.tensor_count),
        " tensores, ", accelerators_summary_, ").</thi", "nk>\n",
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
