# MatrixSinergy App (Android Nativa · Zero-Copy Universal AI Loader)

Prototipo profesional en **Kotlin + Jetpack Compose + C++20/NDK (JNI)** diseñado para montar cualquier modelo IA (`.gguf` o `.pak` estilo Android Asset Delivery / OBB) con **`mmap` zero-copy**, gestión de memoria en **2 niveles** (`ForegroundService` + `onTrimMemory`), autodetección de CPU **big.LITTLE** y soporte opcional de GPU **Vulkan**.

## Arquitectura de módulos

- **Núcleo Nativo C++20 (`app/src/main/cpp/`)**
  - `universal_loader.{h,cpp}`: detecta `.gguf` crudo o `.pak` (ZIP `STORE` con soporte ZIP64 y verificación de alineación a 4096 bytes) a partir de un `fd` POSIX (`ParcelFileDescriptor.detachFd()`) y lo monta con `mmap(PROT_READ, MAP_SHARED)` + `MADV_RANDOM` (cero copias a disco).
  - `cpu_topology.{h,cpp}`: lee `/sys/devices/system/cpu/cpu*/cpufreq/cpuinfo_max_freq` para separar núcleos BIG/LITTLE y calcular hilos óptimos (`gen_threads`, `batch_threads`, máscaras y `poll = 0`).
  - `think_parser.{h,cpp}`: parser en streaming para `<think>...</think>` y `reasoning`, incluso con etiquetas partidas entre chunks.
  - `matrix_engine.{h,cpp}` + `jni_bridge.cpp`: motor con `std::atomic<bool> cancel_flag` para cancelación instantánea y estados `Active / IdleSleep / ColdUnloaded`.
- **Capa Android (`app/src/main/java/com/matrixsinergy/app/`)**
  - `engine/NativeEngine.kt`: puente JNI → `Flow<StreamEvent>`.
  - `service/ModelOrchestratorService.kt`: `ForegroundService` con watchdog 2-niveles (`Idle` 10m / `Cold` 20m), respuesta a `onTrimMemory()` y notificación con botones **Stop / Cold Sleep**.
  - `ui/ChatViewModel.kt`, `ui/ChatScreen.kt`, `MainActivity.kt`: UI Jetpack Compose con selector SAF (`ACTION_OPEN_DOCUMENT`), cajón colapsable de `Thinking` en vivo y telemetría (`TTFT`, `tok/s`).

## Probar el núcleo nativo C++ en Termux/Linux

```bash
cmake -S app/src/main/cpp -B build_native -G Ninja -DMATRIX_BUILD_TESTS=ON
cmake --build build_native
./build_native/test_native_core ~/assetpack_exp/coordinador-4b.pak
```

## Compilar y descargar el APK ARM64

- En **Android Studio**: abrir `MatrixSinergy-App/`, clonar `llama.cpp` en `third_party/llama.cpp` (opcional para inferencia completa) y ejecutar **Build APK**.
- En **GitHub Actions**: `.github/workflows/build-apk.yml` compila en cada `push` a `main` que cambie `android-app/`; también se puede iniciar manualmente.
- **Descarga directa**: [MatrixSinergy-arm64-debug.apk](https://github.com/MatrixSinergy/MatrixSinergy-CLI/releases/download/apk-latest/MatrixSinergy-arm64-debug.apk). El workflow actualiza este enlace al terminar cada compilación correcta. También conserva el APK como artefacto de Actions.
