#include "cpu_topology.h"

#include <algorithm>
#include <cstdio>
#include <fstream>
#include <unistd.h>

namespace matrix {

namespace {

int64_t readCpuMaxFreqKhz(int cpu_id) {
    char path[128];
    std::snprintf(path, sizeof(path),
                  "/sys/devices/system/cpu/cpu%d/cpufreq/cpuinfo_max_freq", cpu_id);
    std::ifstream f(path);
    int64_t freq = 0;
    if (f >> freq) return freq;
    return 0;
}

} // namespace

CpuTopologyInfo detectCpuTopology() {
    CpuTopologyInfo info;
    long n = ::sysconf(_SC_NPROCESSORS_CONF);
    if (n < 1) n = 1;
    if (n > 64) n = 64;
    info.total_cores = static_cast<int>(n);

    std::vector<std::pair<int64_t, int>> freqs;
    freqs.reserve(static_cast<size_t>(info.total_cores));
    int64_t max_freq = 0;
    int64_t min_freq = INT64_MAX;

    for (int i = 0; i < info.total_cores; ++i) {
        int64_t f = readCpuMaxFreqKhz(i);
        freqs.push_back({f, i});
        if (f > max_freq) max_freq = f;
        if (f > 0 && f < min_freq) min_freq = f;
    }

    if (max_freq > 0 && min_freq < max_freq) {
        // Clasificar nucleos BIG (>= 95% de la frecuencia maxima) vs LITTLE
        const int64_t threshold = (max_freq * 95) / 100;
        for (const auto& [f, id] : freqs) {
            if (f >= threshold) info.big_cores.push_back(id);
            else info.little_cores.push_back(id);
        }
    } else {
        for (int i = 0; i < info.total_cores; ++i) info.big_cores.push_back(i);
    }

    // Ordenar por frecuencia descendente para construir mascaras optimas
    std::sort(freqs.begin(), freqs.end(), [](const auto& a, const auto& b) {
        if (a.first != b.first) return a.first > b.first;
        return a.second > b.second;
    });

    // Generacion: priorizar BIG + hasta 2 auxiliares (max 4 hilos para evitar barreras/calor)
    info.recommended_gen_threads = std::min(4, std::max(2, static_cast<int>(info.big_cores.size()) + 2));
    info.recommended_gen_threads = std::min(info.recommended_gen_threads, info.total_cores);

    // Batch/prefill: hasta total_cores - 2 (deja 2 LITTLE libres para Android/UI)
    info.recommended_batch_threads = std::max(info.recommended_gen_threads,
                                              std::min(6, std::max(2, info.total_cores - 2)));

    for (int i = 0; i < info.recommended_gen_threads && i < static_cast<int>(freqs.size()); ++i) {
        info.gen_cpu_mask |= (1ULL << freqs[i].second);
    }
    for (int i = 0; i < info.recommended_batch_threads && i < static_cast<int>(freqs.size()); ++i) {
        info.batch_cpu_mask |= (1ULL << freqs[i].second);
    }

    char buf[160];
    std::snprintf(buf, sizeof(buf),
                  "%d cores (%zu BIG + %zu LITTLE) | gen=-t %d mask=0x%llx | batch=-tb %d mask=0x%llx | poll=0",
                  info.total_cores,
                  info.big_cores.size(),
                  info.little_cores.size(),
                  info.recommended_gen_threads,
                  static_cast<unsigned long long>(info.gen_cpu_mask),
                  info.recommended_batch_threads,
                  static_cast<unsigned long long>(info.batch_cpu_mask));
    info.summary = buf;
    return info;
}

} // namespace matrix
