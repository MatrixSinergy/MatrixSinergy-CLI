# Firebase Studio (Project IDX) environment for MatrixSinergy-App (Android ARM64 + NDK + llama.cpp)
{ pkgs, ... }: {
  channel = "stable-24.05";

  packages = [
    pkgs.jdk17
    pkgs.gradle
    pkgs.cmake
    pkgs.ninja
    pkgs.git
    pkgs.unzip
    pkgs.wget
    pkgs.curl
  ];

  env = {
    JAVA_HOME = "${pkgs.jdk17}";
    ANDROID_HOME = "$HOME/android-sdk";
    ANDROID_SDK_ROOT = "$HOME/android-sdk";
  };

  idx = {
    extensions = [
      "fwcd.kotlin"
      "ms-vscode.cmake-tools"
    ];

    workspace = {
      onCreate = {
        prepare-llama = ''
          mkdir -p android-app/third_party
          if [ ! -d android-app/third_party/llama.cpp ]; then
            git clone --depth 1 https://github.com/ggml-org/llama.cpp.git android-app/third_party/llama.cpp
          fi
        '';
      };
    };
  };
}
