cmake_minimum_required(VERSION 3.22.1)

project("reshift_llama" C CXX)

# Force maximum Release optimization even in Android Debug builds so ggml/llama.cpp never compiles at -O0.
# Avoid -ffast-math so IEEE-754 -INFINITY logit masking in GBNF grammar samplers remains strictly preserved.
set(PERF_COMMON_FLAGS "-O3 -DNDEBUG -funroll-loops -fomit-frame-pointer")
if(ANDROID_ABI STREQUAL "arm64-v8a")
    set(GGML_NEON ON CACHE BOOL "compiler has NEON support" FORCE)
    set(PERF_ARCH_FLAGS "-march=armv8.2-a+fp16+dotprod")
elseif(ANDROID_ABI STREQUAL "armeabi-v7a")
    set(GGML_NEON ON CACHE BOOL "compiler has NEON support" FORCE)
    set(PERF_ARCH_FLAGS "-mfpu=neon-fp16")
else()
    set(PERF_ARCH_FLAGS "")
endif()

set(CMAKE_C_FLAGS "${CMAKE_C_FLAGS} ${PERF_COMMON_FLAGS} ${PERF_ARCH_FLAGS}")
set(CMAKE_CXX_FLAGS "${CMAKE_CXX_FLAGS} ${PERF_COMMON_FLAGS} ${PERF_ARCH_FLAGS} -std=c++17")
set(CMAKE_C_FLAGS_DEBUG "${PERF_COMMON_FLAGS} ${PERF_ARCH_FLAGS}" CACHE STRING "" FORCE)
set(CMAKE_CXX_FLAGS_DEBUG "${PERF_COMMON_FLAGS} ${PERF_ARCH_FLAGS} -std=c++17" CACHE STRING "" FORCE)
set(CMAKE_C_FLAGS_RELEASE "${PERF_COMMON_FLAGS} ${PERF_ARCH_FLAGS}" CACHE STRING "" FORCE)
set(CMAKE_CXX_FLAGS_RELEASE "${PERF_COMMON_FLAGS} ${PERF_ARCH_FLAGS} -std=c++17" CACHE STRING "" FORCE)

# Allow legacy FetchContent CMakeLists (e.g. Keystone 0.9.2) on modern CMake
set(CMAKE_POLICY_VERSION_MINIMUM 3.5 CACHE STRING "" FORCE)

include(FetchContent)

set(RESHIFT_LLAMA_TAG "b13799")
FetchContent_Declare(
    llama_cpp
    URL https://github.com/ggml-org/llama.cpp/archive/refs/tags/${RESHIFT_LLAMA_TAG}.tar.gz
)

set(LLAMA_BUILD_COMMON   OFF CACHE BOOL "disable common utils" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "disable examples" FORCE)
set(LLAMA_BUILD_TESTS    OFF CACHE BOOL "disable tests" FORCE)
set(LLAMA_BUILD_TOOLS    OFF CACHE BOOL "disable tools" FORCE)
set(LLAMA_BUILD_SERVER   OFF CACHE BOOL "disable server" FORCE)
set(LLAMA_BUILD_APP      OFF CACHE BOOL "disable unified app" FORCE)
set(LLAMA_BUILD_UI       OFF CACHE BOOL "disable ui" FORCE)
set(LLAMA_OPENSSL        OFF CACHE BOOL "disable openssl" FORCE)
set(LLAMA_SUBPROCESS     OFF CACHE BOOL "disable subprocess" FORCE)
set(LLAMA_ALL_WARNINGS   OFF CACHE BOOL "disable extra llama warnings" FORCE)
set(BUILD_SHARED_LIBS    OFF CACHE BOOL "build static libs" FORCE)
set(GGML_NATIVE          OFF CACHE BOOL "disable host -march=native for Android cross-compile" FORCE)
set(GGML_VULKAN          OFF CACHE BOOL "disable vulkan" FORCE)
set(GGML_OPENMP          OFF CACHE BOOL "disable OpenMP spin-wait overhead on mobile big.LITTLE" FORCE)
set(GGML_LLAMAFILE       ON  CACHE BOOL "enable llamafile ARM64 NEON/DotProd SGEMM kernels" FORCE)

FetchContent_MakeAvailable(llama_cpp)

if(TARGET ggml)
    target_compile_options(ggml PRIVATE -O3 -DNDEBUG -funroll-loops)
endif()
if(TARGET llama)
    target_compile_options(llama PRIVATE -O3 -DNDEBUG -funroll-loops)
endif()

add_library(
    reshift_llama
    SHARED
    llama-bridge.cpp
)

target_compile_definitions(reshift_llama PRIVATE RESHIFT_LLAMA_TAG="${RESHIFT_LLAMA_TAG}")
target_compile_options(reshift_llama PRIVATE -O3 -DNDEBUG -funroll-loops)

find_library(
    log-lib
    log
)

target_include_directories(reshift_llama PRIVATE
    ${llama_cpp_SOURCE_DIR}/include
    ${llama_cpp_SOURCE_DIR}/ggml/include
)

target_link_libraries(
    reshift_llama
    llama
    ggml
    ${log-lib}
)

find_package(bytehook REQUIRED CONFIG)

add_library(
    reshift_spoofer_native
    SHARED
    spoofer-native.cpp
)

target_link_libraries(
    reshift_spoofer_native
    bytehook::bytehook
    ${log-lib}
)

# ============================================================================
# Capstone 5.0.3 (Multi-Arch Disassembler) + Keystone 0.9.2 (Inline Assembler)
# Scoped to ARM, ARM64 (AArch64), and X86/X86_64 for lean APK footprint.
# ============================================================================

FetchContent_Declare(
    capstone
    URL https://github.com/capstone-engine/capstone/archive/refs/tags/5.0.3.tar.gz
)
set(CAPSTONE_BUILD_STATIC ON CACHE BOOL "" FORCE)
set(CAPSTONE_BUILD_SHARED OFF CACHE BOOL "" FORCE)
set(CAPSTONE_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(CAPSTONE_BUILD_CSTOOL OFF CACHE BOOL "" FORCE)
set(CAPSTONE_BUILD_DIET OFF CACHE BOOL "" FORCE)
set(CAPSTONE_ARCHITECTURE_DEFAULT OFF CACHE BOOL "" FORCE)
set(CAPSTONE_ARM_SUPPORT ON CACHE BOOL "" FORCE)
set(CAPSTONE_ARM64_SUPPORT ON CACHE BOOL "" FORCE)
set(CAPSTONE_X86_SUPPORT ON CACHE BOOL "" FORCE)
FetchContent_MakeAvailable(capstone)

# Keystone 0.9.2 (LLVM 3.9 MC) requires C++11 compatibility flags under modern NDK Clang
set(_SAVED_CXX_FLAGS "${CMAKE_CXX_FLAGS}")
set(_SAVED_CXX_FLAGS_DEBUG "${CMAKE_CXX_FLAGS_DEBUG}")
set(_SAVED_CXX_FLAGS_RELEASE "${CMAKE_CXX_FLAGS_RELEASE}")
set(_KEYSTONE_CXX_FLAGS "-O2 -DNDEBUG -std=c++11 -D_LIBCPP_ENABLE_CXX17_REMOVED_UNARY_BINARY_FUNCTION -Wno-c++11-narrowing -Wno-register -Wno-deprecated-declarations -Wno-unused-but-set-variable")
set(CMAKE_CXX_FLAGS "${_KEYSTONE_CXX_FLAGS}")
set(CMAKE_CXX_FLAGS_DEBUG "${_KEYSTONE_CXX_FLAGS}" CACHE STRING "" FORCE)
set(CMAKE_CXX_FLAGS_RELEASE "${_KEYSTONE_CXX_FLAGS}" CACHE STRING "" FORCE)

FetchContent_Declare(
    keystone
    URL https://github.com/keystone-engine/keystone/archive/refs/tags/0.9.2.tar.gz
)
set(BUILD_LIBS_ONLY ON CACHE BOOL "" FORCE)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(LLVM_TARGETS_TO_BUILD "AArch64;ARM;X86" CACHE STRING "" FORCE)
FetchContent_MakeAvailable(keystone)

# Restore C++17 high-perf flags for ReShift targets
set(CMAKE_CXX_FLAGS "${_SAVED_CXX_FLAGS}")
set(CMAKE_CXX_FLAGS_DEBUG "${_SAVED_CXX_FLAGS_DEBUG}" CACHE STRING "" FORCE)
set(CMAKE_CXX_FLAGS_RELEASE "${_SAVED_CXX_FLAGS_RELEASE}" CACHE STRING "" FORCE)

add_library(
    reshift_asm
    SHARED
    asm-engine-bridge.cpp
)

target_include_directories(reshift_asm PRIVATE
    ${capstone_SOURCE_DIR}/include
    ${keystone_SOURCE_DIR}/include
)

target_link_libraries(
    reshift_asm
    capstone
    keystone
    ${log-lib}
)

# ============================================================================
# Native Root Memory Scanner & Pointer-Chain Finder (process_vm_readv/writev)
# Built as a PIE executable named libreshift_memscan.so so AGP packages it per
# ABI inside the APK for zero-Frida stealth memory scanning via su.
# ============================================================================

add_executable(
    reshift_memscan
    memscan-daemon.cpp
)

set_target_properties(reshift_memscan PROPERTIES
    OUTPUT_NAME "reshift_memscan"
    PREFIX "lib"
    SUFFIX ".so"
)

target_compile_options(reshift_memscan PRIVATE -O3 -DNDEBUG -fPIE -std=c++17)
target_link_options(reshift_memscan PRIVATE -pie)
