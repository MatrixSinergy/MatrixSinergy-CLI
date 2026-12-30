#include "cpu_topology.h"
#include "matrix_engine.h"
#include "think_parser.h"
#include "universal_loader.h"

#include <cassert>
#include <cstdio>
#include <cstdlib>
#include <fcntl.h>
#include <string>
#include <unistd.h>

int main(int argc, char** argv) {
    // 1. Verificar deteccion de topologia big.LITTLE real del telefono
    auto topo = matrix::detectCpuTopology();
    std::printf("[TEST 1] Topology: %s\n", topo.summary.c_str());
    assert(topo.total_cores >= 1);
    assert(topo.recommended_gen_threads >= 1);
    assert(topo.poll_level == 0);

    // 2. Verificar parser de streaming <think>...</think> con etiquetas partidas
    std::string got_think, got_content;
    matrix::ThinkStreamParser parser(
        [&](const std::string& t) { got_think += t; },
        [&](const std::string& c) { got_content += c; }
    );
    const char* chunks[] = {"Hola ", "<thi", "nk>razonando ", "paso 1</th", "ink>\n", "Respuesta final."};
    for (const char* ch : chunks) parser.feedContent(ch);
    parser.flush();
    std::printf("[TEST 2] Think='%s' | Content='%s'\n", got_think.c_str(), got_content.c_str());
    assert(got_think == "razonando paso 1");
    assert(got_content == "Hola Respuesta final.");

    // 3. Verificar carga zero-copy real contra .pak o .gguf si se pasa por argumento
    if (argc >= 2) {
        const char* path = argv[1];
        const char* prompt = argc >= 3 ? argv[2] : "Di solo: MOTOR NATIVO OK";
        int max_tok = argc >= 4 ? std::atoi(argv[3]) : 32;

        int fd = ::open(path, O_RDONLY);
        if (fd < 0) {
            std::fprintf(stderr, "No se pudo abrir %s\n", path);
            return 1;
        }

        matrix::MatrixEngine eng;
        matrix::EngineConfig cfg;
        cfg.n_ctx = 8192;
        cfg.n_batch = 512;
        cfg.n_ubatch = 128;
        cfg.max_tokens = max_tok;
        cfg.repack_weights = true;

        std::string err;
        bool ok = eng.loadFromFd(fd, true, cfg, nullptr, &err);
        if (!ok) {
            std::fprintf(stderr, "loadFromFd failed: %s\n", err.c_str());
            return 1;
        }
        const auto& info = eng.modelInfo();
        std::printf("[TEST 3] Zero-copy mounted: entry=%s format=%d offset=%llu size=%llu gguf_v=%u tensors=%llu kv=%llu align4k=%d\n",
                    info.entry_name.c_str(),
                    static_cast<int>(info.format),
                    static_cast<unsigned long long>(info.data_offset),
                    static_cast<unsigned long long>(info.data_size),
                    info.gguf_version,
                    static_cast<unsigned long long>(info.tensor_count),
                    static_cast<unsigned long long>(info.kv_count),
                    info.page_aligned_4k ? 1 : 0);

        // 4. Inferencia real en streaming
        std::string s_think, s_content;
        matrix::GenerationMetrics metrics{};
        matrix::StreamCallbacks cb;
        cb.on_thinking = [&](const std::string& t) {
            s_think += t;
            std::printf("%s", t.c_str());
            std::fflush(stdout);
        };
        cb.on_content = [&](const std::string& c) {
            s_content += c;
            std::printf("%s", c.c_str());
            std::fflush(stdout);
        };
        cb.on_complete = [&](const matrix::GenerationMetrics& m) { metrics = m; };
        cb.on_error = [&](const std::string& e) { std::fprintf(stderr, "ERROR: %s\n", e.c_str()); };

        std::printf("[TEST 4] Streaming output: ");
        std::fflush(stdout);
        bool gen_ok = eng.generateStream(prompt, cb);
        std::printf("\n[TEST 4] Metrics: ttft=%.1fms total=%.1fms prompt_tok=%d gen_tok=%d speed=%.2f tok/s cancelled=%d\n",
                    metrics.ttft_ms, metrics.total_ms, metrics.prompt_tokens,
                    metrics.generated_tokens, metrics.tokens_per_sec, metrics.cancelled ? 1 : 0);
        if (!gen_ok || (s_think.empty() && s_content.empty())) {
            std::fprintf(stderr, "Generation failed or empty\n");
            return 1;
        }

        eng.sleepIdle();
        assert(eng.state() == matrix::EngineState::IdleSleeping);
        eng.unloadCold();
        assert(eng.state() == matrix::EngineState::ColdUnloaded);
        std::printf("[TEST 5] 2-level lifecycle (Active -> IdleSleep -> ColdUnload) PASSED\n");
    }

    std::printf("ALL NATIVE CORE + LLAMA.CPP TESTS PASSED!\n");
    return 0;
}
