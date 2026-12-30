#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
APP_DIR="$ROOT_DIR/android-app"
SDK_DIR="${ANDROID_HOME:-$HOME/android-sdk}"

echo "[1/4] Verificando Android SDK/NDK en $SDK_DIR..."
mkdir -p "$SDK_DIR/cmdline-tools"
if [ ! -x "$SDK_DIR/cmdline-tools/latest/bin/sdkmanager" ]; then
  TMP_ZIP="/tmp/cmdline-tools.zip"
  curl -fsSL "https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip" -o "$TMP_ZIP"
  unzip -qo "$TMP_ZIP" -d "$SDK_DIR/cmdline-tools"
  mv "$SDK_DIR/cmdline-tools/cmdline-tools" "$SDK_DIR/cmdline-tools/latest"
  rm -f "$TMP_ZIP"
fi

export ANDROID_HOME="$SDK_DIR"
export ANDROID_SDK_ROOT="$SDK_DIR"
export PATH="$SDK_DIR/cmdline-tools/latest/bin:$SDK_DIR/platform-tools:$PATH"

yes | sdkmanager --licenses >/dev/null 2>&1 || true
sdkmanager "platforms;android-35" "build-tools;35.0.0" "ndk;27.2.12479018" "cmake;3.22.1"

echo "[2/4] Verificando llama.cpp..."
mkdir -p "$APP_DIR/third_party"
if [ ! -d "$APP_DIR/third_party/llama.cpp" ]; then
  git clone --depth 1 https://github.com/ggml-org/llama.cpp.git "$APP_DIR/third_party/llama.cpp"
fi

echo "[3/4] Escribiendo local.properties..."
echo "sdk.dir=$SDK_DIR" > "$APP_DIR/local.properties"

echo "[4/4] Compilando APK ARM64 debug..."
cd "$APP_DIR"
gradle assembleDebug --no-daemon

APK="$APP_DIR/app/build/outputs/apk/debug/app-debug.apk"
echo "LISTO: $APK"
ls -lh "$APK"
