cmake_minimum_required(VERSION 3.22.1)
project(matrix_engine LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

option(MATRIX_ENABLE_VULKAN "Enable Vulkan GPU backend when llama.cpp is present" ON)
option(MATRIX_UNIVERSAL_CPU "Build dynamic multi-variant CPU backends (armv8.0/8.2/8.6)" ON)
option(MATRIX_BUILD_TESTS "Build standalone native unit tests" OFF)
set(MATRIX_LLAMA_PREBUILT_SRC "" CACHE PATH "Path to existing llama.cpp source tree (headers)")
set(MATRIX_LLAMA_PREBUILT_LIB_DIR "" CACHE PATH "Path to prebuilt libllama.so/libggml.so directory")

set(CORE_SOURCES
    universal_loader.cpp
    cpu_topology.cpp
    think_parser.cpp
    matrix_engine.cpp
)

add_library(matrix_core STATIC ${CORE_SOURCES})
target_include_directories(matrix_core PUBLIC ${CMAKE_CURRENT_SOURCE_DIR})
target_compile_options(matrix_core PRIVATE -Wall -Wextra -O3)

set(LLAMA_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../../../../third_party/llama.cpp")
if (MATRIX_LLAMA_PREBUILT_SRC AND MATRIX_LLAMA_PREBUILT_LIB_DIR)
    message(STATUS "Linking prebuilt llama.cpp from ${MATRIX_LLAMA_PREBUILT_LIB_DIR}")
    target_include_directories(matrix_core PUBLIC
        "${MATRIX_LLAMA_PREBUILT_SRC}/include"
        "${MATRIX_LLAMA_PREBUILT_SRC}/ggml/include"
    )
    target_compile_definitions(matrix_core PUBLIC MATRIX_WITH_LLAMA=1)
    target_link_directories(matrix_core PUBLIC "${MATRIX_LLAMA_PREBUILT_LIB_DIR}")
    target_link_libraries(matrix_core PUBLIC llama ggml ggml-base ggml-cpu)
elseif (EXISTS "${LLAMA_DIR}/CMakeLists.txt")
    set(BUILD_SHARED_LIBS ON CACHE BOOL "" FORCE)
    set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
    set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
    set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
    set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
    set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
    if (MATRIX_UNIVERSAL_CPU)
        set(GGML_BACKEND_DL ON CACHE BOOL "" FORCE)
        set(GGML_CPU_ALL_VARIANTS ON CACHE BOOL "" FORCE)
    endif()
    if (MATRIX_ENABLE_VULKAN)
        set(GGML_VULKAN ON CACHE BOOL "" FORCE)
        if (ANDROID)
            include(FetchContent)
            FetchContent_Declare(
                vulkan_headers
                URL https://github.com/KhronosGroup/Vulkan-Headers/archive/refs/tags/v1.4.304.tar.gz
                SOURCE_SUBDIR unused
            )
            FetchContent_Declare(
                vulkan_hpp
                URL https://github.com/KhronosGroup/Vulkan-Hpp/archive/refs/tags/v1.4.304.tar.gz
                SOURCE_SUBDIR unused
            )
            FetchContent_MakeAvailable(vulkan_headers vulkan_hpp)
            set(Vulkan_INCLUDE_DIR "${vulkan_headers_SOURCE_DIR}/include" CACHE PATH "" FORCE)
            # Vulkan 1.1 (vkGetPhysicalDeviceFeatures2) existe desde Android API 29;
            # al cargarse via dlopen (GGML_BACKEND_DL), Android 8-9 hace fallback limpio a CPU.
            set(_vk_lib_29 "${CMAKE_SYSROOT}/usr/lib/aarch64-linux-android/29/libvulkan.so")
            if (EXISTS "${_vk_lib_29}")
                set(Vulkan_LIBRARY "${_vk_lib_29}" CACHE FILEPATH "" FORCE)
            endif()
            include_directories(BEFORE
                "${vulkan_hpp_SOURCE_DIR}"
                "${vulkan_headers_SOURCE_DIR}/include"
            )
        endif()
    endif()
    add_subdirectory("${LLAMA_DIR}" "${CMAKE_BINARY_DIR}/llama_build")
    if (ANDROID AND MATRIX_ENABLE_VULKAN AND TARGET ggml-vulkan)
        target_include_directories(ggml-vulkan BEFORE PRIVATE
            "${vulkan_hpp_SOURCE_DIR}"
            "${vulkan_headers_SOURCE_DIR}/include"
        )
    endif()
    target_compile_definitions(matrix_core PUBLIC MATRIX_WITH_LLAMA=1)
    target_link_libraries(matrix_core PUBLIC llama ggml)
endif()

if (ANDROID)
    target_link_libraries(matrix_core PUBLIC log)
    add_library(matrix_engine SHARED jni_bridge.cpp)
    target_link_libraries(matrix_engine PRIVATE matrix_core log android)
endif()

if (MATRIX_BUILD_TESTS)
    add_executable(test_native_core test_native_core.cpp)
    target_link_libraries(test_native_core PRIVATE matrix_core)
    if (MATRIX_LLAMA_PREBUILT_LIB_DIR)
        set_target_properties(test_native_core PROPERTIES
            BUILD_RPATH "${MATRIX_LLAMA_PREBUILT_LIB_DIR}"
        )
    endif()
endif()
