# MatrixSinergy CLI

Stack completo para ejecutar modelos IA locales en Android/Termux con montaje **zero-copy estilo Android Asset Delivery / OBB**, orquestación de memoria en 2 niveles y CLI interactivo con streaming asíncrono.

## Arquitectura (Asset Delivery → CLI)

1. **Asset Delivery (`assetpack_exp/`)**
   - `pack_model.py`: empaqueta cualquier modelo `.gguf` en un contenedor `.pak` (ZIP `STORE`) con alineación estricta a **4096 bytes** para `mmap` zero-copy sin extraer a disco.
   - `assetpack_mount.c`: biblioteca `LD_PRELOAD` (`libassetpack_mount.so`) que expone el rango `[offset, offset+size)` del `.pak` como archivo virtual (`/assetpack/model.gguf`), interceptando `open`/`openat`, `stat`/`fstat`, `access`, `lseek`, `read` (acotado al tamaño del asset), `pread`, `mmap`, `dup`/`dup2`/`dup3`/`fcntl` y `fopen`/`fseek`/`ftell`.
   - `orchestrator.py`: proxy en socket Unix privado (`0600`) con ciclo de vida de 2 niveles:
     - **Nivel 1 (`--idle-sleep`)**: `llama-server` entra en reposo liberando VRAM/RAM.
     - **Nivel 2 (`--cold-sleep`)**: apaga `llama-server` completamente (~15–24 MB de proxy) y lo despierta bajo demanda.
     - Optimizado para ARM64 big.LITTLE (`--flash-attn on`, `-b 512 -ub 128`, `-t 4 -tb 6`, `--cpu-range 4-7`, `--poll 0`, `--no-repack`, KV `q4_0`).

2. **CLI y Gestión (`matrix.py`, `matrix_guard.py`, `matrix_mem.py`)**
   - `matrix.py` / `matrix`: interfaz REPL y de un solo turno para modelos `pak:*`, `local:*` y `api:*` con streaming token a token, cajón de `Thinking` en vivo (`reasoning_content` e inline `<think>...</think>`), cancelación inmediata con `Ctrl+C` y herramientas de shell/archivos.
   - `matrix_guard.py`: guardián de RAM/OOM para Termux (compatible con el ciclo de vida de `pak:`).
   - `matrix_mem.py`: memoria flash de sesión y trazas JSONL.

## Compilación y uso rápido

```bash
# 1. Compilar el shim zero-copy
cc -O2 -Wall -Wextra -shared -fPIC assetpack_exp/assetpack_mount.c -o assetpack_exp/libassetpack_mount.so -ldl

# 2. Empaquetar cualquier modelo GGUF en un Asset Pack alineado a 4KB
python3 assetpack_exp/pack_model.py ~/models/tu-modelo.gguf assetpack_exp/tu-modelo.pak

# 3. Usar desde MatrixSinergy CLI
./matrix use pak:tu-modelo
./matrix
```
