cmake_minimum_required(VERSION 3.22.1)

project("localllm" VERSION 1.0.0 LANGUAGES C CXX)

set(CMAKE_C_STANDARD 11)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# llama.cpp (git submodule, pinned tag). Built only for arm64-v8a.
set(LLAMA_SRC ${CMAKE_CURRENT_LIST_DIR}/../../../../third_party/llama.cpp)
if(NOT EXISTS ${LLAMA_SRC}/CMakeLists.txt)
    message(FATAL_ERROR "llama.cpp not found. Run: git submodule update --init --depth 1")
endif()

if(ANDROID_ABI STREQUAL "arm64-v8a")
    set(GGML_SYSTEM_ARCH "ARM")
    # KleidiAI: Arm-optimized micro-kernels for Q4_0/Q8_0 matmul on CPU.
    set(GGML_CPU_KLEIDIAI ON CACHE BOOL "" FORCE)
    set(GGML_OPENMP ON CACHE BOOL "" FORCE)
else()
    message(FATAL_ERROR "Unsupported ABI: ${ANDROID_ABI}. Only arm64-v8a is built.")
endif()

add_subdirectory(${LLAMA_SRC} build-llama)

add_library(localllm SHARED llm_jni.cpp)

target_include_directories(localllm PRIVATE
        ${LLAMA_SRC}
        ${LLAMA_SRC}/common
        ${LLAMA_SRC}/include
        ${LLAMA_SRC}/ggml/include
        ${LLAMA_SRC}/ggml/src)

target_compile_options(localllm PRIVATE -O3 -fvisibility=hidden)
target_link_options(localllm PRIVATE -Wl,--gc-sections -Wl,-z,max-page-size=16384)

target_link_libraries(localllm llama llama-common android log)
