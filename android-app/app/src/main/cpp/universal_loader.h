#pragma once

#include <cstddef>
#include <cstdint>
#include <string>

namespace matrix {

enum class ModelContainerFormat {
    Unknown = 0,
    RawGguf = 1,
    AlignedPakZip = 2,
};

struct ModelProbeResult {
    bool ok = false;
    ModelContainerFormat format = ModelContainerFormat::Unknown;
    uint64_t data_offset = 0;
    uint64_t data_size = 0;
    uint32_t gguf_version = 0;
    uint64_t tensor_count = 0;
    uint64_t kv_count = 0;
    bool page_aligned_4k = false;
    std::string entry_name;
    std::string error;
};

class MappedModel {
public:
    MappedModel() = default;
    ~MappedModel();

    MappedModel(const MappedModel&) = delete;
    MappedModel& operator=(const MappedModel&) = delete;
    MappedModel(MappedModel&& other) noexcept;
    MappedModel& operator=(MappedModel&& other) noexcept;

    bool mapFromFd(int fd, bool take_ownership, ModelProbeResult* out_probe = nullptr);
    void unmap();

    bool isMapped() const { return mapped_ptr_ != nullptr; }
    const uint8_t* data() const { return mapped_ptr_; }
    uint64_t size() const { return probe_.data_size; }
    uint64_t offset() const { return probe_.data_offset; }
    const ModelProbeResult& probe() const { return probe_; }

private:
    int fd_ = -1;
    bool owns_fd_ = false;
    uint8_t* mapped_ptr_ = nullptr;
    size_t mapped_len_ = 0;
    ModelProbeResult probe_{};
};

// Inspects any GGUF or 4KB-aligned Asset Pack (.pak / ZIP STORE) via POSIX fd.
ModelProbeResult probeModelFd(int fd);

} // namespace matrix
