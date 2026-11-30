# VoiceBook native code: llama.cpp (for the AI scene reader) + a small JNI bridge.
cmake_minimum_required(VERSION 3.22.1)
project(voicebook_llm C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# llama.cpp is far too slow unoptimised, so build it optimised even in debug builds of the app.
set(CMAKE_BUILD_TYPE Release CACHE STRING "" FORCE)

if(ANDROID_ABI STREQUAL "arm64-v8a" OR ANDROID_ABI STREQUAL "x86_64")
    include(FetchContent)

    # Only the library: no tools, examples, tests, server, networking.
    set(LLAMA_BUILD_COMMON   OFF CACHE BOOL "" FORCE)
    set(LLAMA_BUILD_TESTS    OFF CACHE BOOL "" FORCE)
    set(LLAMA_BUILD_TOOLS    OFF CACHE BOOL "" FORCE)
    set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
    set(LLAMA_BUILD_SERVER   OFF CACHE BOOL "" FORCE)
    set(LLAMA_BUILD_APP      OFF CACHE BOOL "" FORCE)
    set(LLAMA_CURL           OFF CACHE BOOL "" FORCE)
    set(LLAMA_OPENSSL        OFF CACHE BOOL "" FORCE)
    set(BUILD_SHARED_LIBS    OFF CACHE BOOL "" FORCE)   # linked into libvoicebook_llm.so
    set(GGML_NATIVE          OFF CACHE BOOL "" FORCE)   # cross-compiling for the phone
    set(GGML_CCACHE          OFF CACHE BOOL "" FORCE)

    if(ANDROID_ABI STREQUAL "arm64-v8a")
        # Snapdragon 845 and later (2018+) have dot-product and fp16 instructions.
        set(GGML_CPU_ARM_ARCH "armv8.2-a+dotprod+fp16" CACHE STRING "" FORCE)
        set(GGML_OPENMP ON CACHE BOOL "" FORCE)
    else()
        set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
    endif()

    # Pinned to the llama.cpp version this was tested with (2026-11-29).
    FetchContent_Declare(llama_cpp
        URL https://github.com/ggml-org/llama.cpp/archive/f6d944f6d5d3fd08e21414811d592a68d1f2c558.tar.gz
    )
    FetchContent_MakeAvailable(llama_cpp)

    add_library(voicebook_llm SHARED llm_core.cpp llm_jni.cpp)
    target_link_libraries(voicebook_llm PRIVATE llama log)
else()
    add_library(voicebook_llm SHARED llm_stub.cpp)
endif()
