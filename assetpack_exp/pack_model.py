#!/data/data/com.termux/files/usr/bin/python3
"""
pack_model.py - Empaqueta un modelo GGUF en un Asset Pack (.pak / ZIP STORE)
con alineacion estricta a 4096 bytes (estilo Android OBB / Play Asset Delivery)
para permitir mmap zero-copy sin extraer a disco.
"""
import argparse
import json
import os
import struct
import sys
import time
import zipfile

ALIGN = 4096
BUF_SIZE = 8 * 1024 * 1024  # 8 MiB


def write_aligned_zip(gguf_path: str, out_pak: str, asset_name: str):
    gguf_path = os.path.realpath(gguf_path)
    if not os.path.isfile(gguf_path):
        raise FileNotFoundError(f"No existe el modelo: {gguf_path}")

    size = os.path.getsize(gguf_path)
    entry_path = f"assets/{asset_name}"
    manifest = {
        "format": "assetpack-obb-v1",
        "asset": entry_path,
        "size": size,
        "align": ALIGN,
        "created_at": int(time.time()),
    }
    manifest_bytes = json.dumps(manifest, indent=2).encode("utf-8")

    os.makedirs(os.path.dirname(os.path.abspath(out_pak)), exist_ok=True)
    tmp_pak = out_pak + ".tmp"

    print(f"[pack] Origen : {gguf_path} ({size / (1024**3):.2f} GiB)")
    print(f"[pack] Destino: {out_pak}")

    with zipfile.ZipFile(tmp_pak, "w", compression=zipfile.ZIP_STORED, allowZip64=True) as zf:
        # 1. Guardar manifest.json primero
        zf.writestr("manifest.json", manifest_bytes)

        # 2. Calcular padding en el extra field para que los datos del GGUF
        #    empiecen exactamente en un multiplo de 4096 bytes.
        #    Local File Header = 30 + len(filename) + len(extra)
        #    Si size >= 0xFFFFFFFF o offset >= 0xFFFFFFFF, zipfile agrega ZIP64 extra (20 bytes)
        cur_pos = zf.fp.tell()
        name_bytes = entry_path.encode("utf-8")
        # Usamos ZipInfo manual con force_zip64 si hace falta
        zinfo = zipfile.ZipInfo(entry_path)
        zinfo.compress_type = zipfile.ZIP_STORED
        zinfo.file_size = size
        zinfo.compress_size = size

        # Estimar tamano del header sin nuestro padding:
        # 30 bytes fijos + len(name_bytes) + (20 bytes si force_zip64)
        force_zip64 = (size >= zipfile.ZIP64_LIMIT) or (cur_pos >= zipfile.ZIP64_LIMIT)
        base_hdr = 30 + len(name_bytes) + (20 if force_zip64 else 0)
        rem = (cur_pos + base_hdr) % ALIGN
        pad_len = (ALIGN - rem) % ALIGN
        # Si pad_len esta entre 1 y 3, no cabe un bloque extra ZIP valido (min 4 bytes: id+len),
        # asi que sumamos ALIGN.
        if 0 < pad_len < 4:
            pad_len += ALIGN
        if pad_len >= 4:
            # Extra field header: tag 0xFFFF (privado) + uint16 payload_len + ceros
            zinfo.extra = struct.pack("<HH", 0xFFFF, pad_len - 4) + (b"\x00" * (pad_len - 4))

        t0 = time.time()
        copied = 0
        with zf.open(zinfo, "w", force_zip64=force_zip64) as dst, open(gguf_path, "rb") as src:
            while True:
                chunk = src.read(BUF_SIZE)
                if not chunk:
                    break
                dst.write(chunk)
                copied += len(chunk)
                if copied % (256 * 1024 * 1024) < BUF_SIZE:
                    pct = copied * 100.0 / size
                    print(f"[pack] {pct:5.1f}% ({copied / (1024**2):.0f} MiB)", flush=True)

        dt = max(time.time() - t0, 0.001)
        print(f"[pack] Copiado en {dt:.1f}s ({(size / (1024**2)) / dt:.1f} MiB/s)")

    os.replace(tmp_pak, out_pak)
    os.chmod(out_pak, 0o600)  # Solo el usuario dueño puede leer el pack

    # Verificar offset real en el ZIP final
    offset, real_size = inspect_pack(out_pak, entry_path)
    print(f"[pack] Verificado: entry={entry_path} offset={offset} (align%4096={offset % ALIGN}) size={real_size}")
    if offset % ALIGN != 0:
        raise RuntimeError(f"Error de alineacion: offset={offset} no es multiplo de {ALIGN}")
    if real_size != size:
        raise RuntimeError(f"Error de tamano: {real_size} != {size}")


def inspect_pack(pak_path: str, entry_path: str = None):
    with zipfile.ZipFile(pak_path, "r") as zf:
        if entry_path is None:
            manifest = json.loads(zf.read("manifest.json").decode("utf-8"))
            entry_path = manifest["asset"]
        info = zf.getinfo(entry_path)
        if info.compress_type != zipfile.ZIP_STORED:
            raise RuntimeError("El asset esta comprimido; debe ser ZIP_STORED para mmap zero-copy")
        # Leer Local File Header para obtener el offset exacto de los datos
        with open(pak_path, "rb") as f:
            f.seek(info.header_offset)
            lfh = f.read(30)
            sig, _, _, _, _, _, _, _, _, fname_len, extra_len = struct.unpack("<IHHHHHIIIHH", lfh)
            if sig != 0x04034B50:
                raise RuntimeError("Firma Local File Header invalida")
            data_offset = info.header_offset + 30 + fname_len + extra_len
            return data_offset, info.file_size


def main():
    ap = argparse.ArgumentParser(description="Empaquetador Asset Pack alineado a 4KB")
    ap.add_argument("gguf", help="Ruta al archivo .gguf origen")
    ap.add_argument("out", help="Ruta al .pak de salida")
    ap.add_argument("--name", help="Nombre del asset dentro del pack", default=None)
    args = ap.parse_args()
    name = args.name or os.path.basename(os.path.realpath(args.gguf))
    write_aligned_zip(args.gguf, args.out, name)


if __name__ == "__main__":
    main()
