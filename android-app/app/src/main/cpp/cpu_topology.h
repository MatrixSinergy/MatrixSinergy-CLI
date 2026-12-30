#pragma once

#include <cstdint>
#include <string>
#include <vector>

namespace matrix {

struct CpuTopologyInfo {
    int total_cores = 1;
    std::vector<int> big_cores;
    std::vector<int> little_cores;
    int recommended_gen_threads = 2;
    int recommended_batch_threads = 4;
    uint64_t gen_cpu_mask = 0;
    uint64_t batch_cpu_mask = 0;
    int poll_level = 0; // 0 evita spin-wait y thermal throttling en Android
    std::string summary;
};

CpuTopologyInfo detectCpuTopology();

} // namespace matrix
