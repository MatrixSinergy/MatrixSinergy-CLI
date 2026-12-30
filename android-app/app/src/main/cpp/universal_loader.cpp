#include "universal_loader.h"

#include <cstring>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>
#include <vector>

namespace matrix {

namespace {

constexpr uint32_t kGgufMagic = 0x46554747u;   // "GGUF" little-endian
constexpr uint32_t kZipLfhSig = 0x04034B50u;   // "PK\x03\x04"
constexpr uint32_t kZipCdhSig = 0x02014B50u;   // "PK\x01\x02"
constexpr uint32_t kZipEocdSig = 0x06054B50u;  // "PK\x05\x06"
constexpr uint32_t kZip64LocSig = 0x07064B50u; // "PK\x06\x07"
constexpr uint32_t kZip64EocdSig = 0x06064B50u;// "PK\x06\x06"
constexpr uint64_t kAlign4K = 4096u;

inline uint16_t readU16(const uint8_t* p) {
    return static_cast<uint16_t>(p[0]) | (static_cast<uint16_t>(p[1]) << 8);
}

inline uint32_t readU32(const uint8_t* p) {
    return static_cast<uint32_t>(p[0]) |
           (static_cast<uint32_t>(p[1]) << 8) |
           (static_cast<uint32_t>(p[2]) << 16) |
           (static_cast<uint32_t>(p[3]) << 24);
}

inline uint64_t readU64(const uint8_t* p) {
    return static_cast<uint64_t>(readU32(p)) |
           (static_cast<uint64_t>(readU32(p + 4)) << 32);
}

bool preadExact(int fd, void* buf, size_t len, uint64_t off) {
    uint8_t* dst = static_cast<uint8_t*>(buf);
    size_t done = 0;
    while (done < len) {
        ssize_t n = ::pread(fd, dst + done, len - done, static_cast<off_t>(off + done));
        if (n <= 0) return false;
        done += static_cast<size_t>(n);
    }
    return true;
}

bool parseGgufHeader(int fd, uint64_t offset, ModelProbeResult& res) {
    uint8_t hdr[24];
    if (!preadExact(fd, hdr, sizeof(hdr), offset)) {
        res.error = "No se pudo leer la cabecera GGUF";
        return false;
    }
    if (readU32(hdr) != kGgufMagic) {
        res.error = "Firma GGUF invalida en el offset del modelo";
        return false;
    }
    res.gguf_version = readU32(hdr + 4);
    res.tensor_count = readU64(hdr + 8);
    res.kv_count = readU64(hdr + 16);
    return true;
}

bool probeZipPak(int fd, uint64_t file_size, ModelProbeResult& res) {
    // Buscar End of Central Directory (ultimos 64 KiB + 22 bytes)
    const uint64_t search_len = file_size < 65558u ? file_size : 65558u;
    const uint64_t search_off = file_size - search_len;
    std::vector<uint8_t> tail(static_cast<size_t>(search_len));
    if (!preadExact(fd, tail.data(), tail.size(), search_off)) {
        res.error = "No se pudo leer EOCD del .pak";
        return false;
    }

    int64_t eocd_idx = -1;
    for (int64_t i = static_cast<int64_t>(tail.size()) - 22; i >= 0; --i) {
        if (readU32(tail.data() + i) == kZipEocdSig) {
            eocd_idx = i;
            break;
        }
    }
    if (eocd_idx < 0) {
        res.error = "EOCD ZIP no encontrado en el .pak";
        return false;
    }

    const uint8_t* eocd = tail.data() + eocd_idx;
    uint64_t cd_entries = readU16(eocd + 10);
    uint64_t cd_size = readU32(eocd + 12);
    uint64_t cd_offset = readU32(eocd + 16);

    // Soporte ZIP64 para modelos > 4 GiB
    if (cd_offset == 0xFFFFFFFFu || cd_size == 0xFFFFFFFFu || cd_entries == 0xFFFFu) {
        if (eocd_idx >= 20 && readU32(eocd - 20) == kZip64LocSig) {
            uint64_t z64_off = readU64(eocd - 12);
            uint8_t z64[56];
            if (preadExact(fd, z64, sizeof(z64), z64_off) && readU32(z64) == kZip64EocdSig) {
                cd_entries = readU64(z64 + 32);
                cd_size = readU64(z64 + 40);
                cd_offset = readU64(z64 + 48);
            }
        }
    }

    if (cd_size == 0 || cd_size > 16u * 1024u * 1024u || cd_offset + cd_size > file_size) {
        res.error = "Directorio central ZIP invalido";
        return false;
    }

    std::vector<uint8_t> cd(static_cast<size_t>(cd_size));
    if (!preadExact(fd, cd.data(), cd.size(), cd_offset)) {
        res.error = "No se pudo leer el directorio central ZIP";
        return false;
    }

    size_t pos = 0;
    for (uint64_t idx = 0; idx < cd_entries && pos + 46 <= cd.size(); ++idx) {
        const uint8_t* ent = cd.data() + pos;
        if (readU32(ent) != kZipCdhSig) break;
        const uint16_t method = readU16(ent + 10);
        uint64_t comp_size = readU32(ent + 20);
        uint64_t uncomp_size = readU32(ent + 24);
        const uint16_t name_len = readU16(ent + 28);
        const uint16_t extra_len = readU16(ent + 30);
        const uint16_t comment_len = readU16(ent + 32);
        uint64_t lfh_off = readU32(ent + 42);

        if (pos + 46 + name_len + extra_len + comment_len > cd.size()) break;
        std::string name(reinterpret_cast<const char*>(ent + 46), name_len);

        // Parsear ZIP64 extra field si alguno es 0xFFFFFFFF
        const uint8_t* ex = ent + 46 + name_len;
        size_t ex_pos = 0;
        while (ex_pos + 4 <= extra_len) {
            uint16_t tag = readU16(ex + ex_pos);
            uint16_t sz = readU16(ex + ex_pos + 2);
            if (ex_pos + 4 + sz > extra_len) break;
            if (tag == 0x0001u) {
                const uint8_t* zp = ex + ex_pos + 4;
                size_t zrem = sz;
                if (uncomp_size == 0xFFFFFFFFu && zrem >= 8) { uncomp_size = readU64(zp); zp += 8; zrem -= 8; }
                if (comp_size == 0xFFFFFFFFu && zrem >= 8) { comp_size = readU64(zp); zp += 8; zrem -= 8; }
                if (lfh_off == 0xFFFFFFFFu && zrem >= 8) { lfh_off = readU64(zp); zp += 8; zrem -= 8; }
            }
            ex_pos += 4 + sz;
        }

        const bool is_gguf_entry = name.size() >= 5 &&
            name.compare(name.size() - 5, 5, ".gguf") == 0;
        if (is_gguf_entry) {
            if (method != 0) {
                res.error = "El asset .gguf esta comprimido; requiere ZIP STORE para mmap zero-copy";
                return false;
            }
            uint8_t lfh[30];
            if (!preadExact(fd, lfh, sizeof(lfh), lfh_off) || readU32(lfh) != kZipLfhSig) {
                res.error = "Local File Header invalido para " + name;
                return false;
            }
            const uint16_t lfh_name_len = readU16(lfh + 26);
            const uint16_t lfh_extra_len = readU16(lfh + 28);
            const uint64_t data_off = lfh_off + 30u + lfh_name_len + lfh_extra_len;

            res.format = ModelContainerFormat::AlignedPakZip;
            res.entry_name = name;
            res.data_offset = data_off;
            res.data_size = uncomp_size;
            res.page_aligned_4k = (data_off % kAlign4K) == 0;
            if (!res.page_aligned_4k) {
                res.error = "Offset del .pak no alineado a 4096 bytes";
                return false;
            }
            if (data_off + uncomp_size > file_size) {
                res.error = "Rango de datos del .pak excede el tamano del archivo";
                return false;
            }
            if (!parseGgufHeader(fd, data_off, res)) return false;
            res.ok = true;
            return true;
        }

        pos += 46u + name_len + extra_len + comment_len;
    }

    res.error = "No se encontro ninguna entrada .gguf dentro del .pak";
    return false;
}

} // namespace

ModelProbeResult probeModelFd(int fd) {
    ModelProbeResult res;
    if (fd < 0) {
        res.error = "Descriptor de archivo invalido";
        return res;
    }
    struct stat st{};
    uint64_t file_size = 0;
    if (::fstat(fd, &st) == 0 && st.st_size > 24) {
        file_size = static_cast<uint64_t>(st.st_size);
    } else {
        // Fallback para proveedores SAF (ej. TB321FU / DocumentsProvider) donde fstat puede devolver 0
        off_t end_pos = ::lseek(fd, 0, SEEK_END);
        if (end_pos > 24) {
            file_size = static_cast<uint64_t>(end_pos);
            ::lseek(fd, 0, SEEK_SET);
        }
    }
    if (file_size <= 24) {
        res.error = "No se pudo consultar tamano del archivo (SAF/fd vacio)";
        return res;
    }

    uint8_t magic_buf[4];
    if (!preadExact(fd, magic_buf, sizeof(magic_buf), 0)) {
        res.error = "No se pudo leer la firma del archivo";
        return res;
    }
    const uint32_t magic = readU32(magic_buf);
    if (magic == kGgufMagic) {
        res.format = ModelContainerFormat::RawGguf;
        res.data_offset = 0;
        res.data_size = file_size;
        res.page_aligned_4k = true;
        res.entry_name = "model.gguf";
        if (parseGgufHeader(fd, 0, res)) {
            res.ok = true;
        }
        return res;
    }
    if (magic == kZipLfhSig) {
        probeZipPak(fd, file_size, res);
        return res;
    }

    res.error = "Formato no soportado (esperado .gguf o .pak ZIP STORE)";
    return res;
}

MappedModel::~MappedModel() {
    unmap();
}

MappedModel::MappedModel(MappedModel&& other) noexcept
    : fd_(other.fd_),
      owns_fd_(other.owns_fd_),
      mapped_ptr_(other.mapped_ptr_),
      mapped_len_(other.mapped_len_),
      probe_(std::move(other.probe_)) {
    other.fd_ = -1;
    other.owns_fd_ = false;
    other.mapped_ptr_ = nullptr;
    other.mapped_len_ = 0;
}

MappedModel& MappedModel::operator=(MappedModel&& other) noexcept {
    if (this != &other) {
        unmap();
        fd_ = other.fd_;
        owns_fd_ = other.owns_fd_;
        mapped_ptr_ = other.mapped_ptr_;
        mapped_len_ = other.mapped_len_;
        probe_ = std::move(other.probe_);
        other.fd_ = -1;
        other.owns_fd_ = false;
        other.mapped_ptr_ = nullptr;
        other.mapped_len_ = 0;
    }
    return *this;
}

bool MappedModel::mapFromFd(int fd, bool take_ownership, ModelProbeResult* out_probe) {
    unmap();
    ModelProbeResult p = probeModelFd(fd);
    if (out_probe) *out_probe = p;
    if (!p.ok) {
        if (take_ownership && fd >= 0) ::close(fd);
        return false;
    }

    void* ptr = ::mmap(nullptr, static_cast<size_t>(p.data_size),
                       PROT_READ, MAP_SHARED, fd, static_cast<off_t>(p.data_offset));
    if (ptr == MAP_FAILED) {
        p.ok = false;
        p.error = "mmap zero-copy fallo";
        if (out_probe) *out_probe = p;
        if (take_ownership && fd >= 0) ::close(fd);
        return false;
    }

    // Sugerir al kernel lectura bajo demanda sin precargar agresivamente toda la RAM
    ::madvise(ptr, static_cast<size_t>(p.data_size), MADV_RANDOM);

    fd_ = fd;
    owns_fd_ = take_ownership;
    mapped_ptr_ = static_cast<uint8_t*>(ptr);
    mapped_len_ = static_cast<size_t>(p.data_size);
    probe_ = std::move(p);
    return true;
}

void MappedModel::unmap() {
    if (mapped_ptr_ != nullptr) {
        ::munmap(mapped_ptr_, mapped_len_);
        mapped_ptr_ = nullptr;
        mapped_len_ = 0;
    }
    if (owns_fd_ && fd_ >= 0) {
        ::close(fd_);
    }
    fd_ = -1;
    owns_fd_ = false;
}

} // namespace matrix
