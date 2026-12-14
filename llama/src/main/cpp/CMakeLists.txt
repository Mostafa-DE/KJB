cmake_minimum_required(VERSION 3.22.1)

project(nuqta C CXX)

# KJB patch: at most 2 compile jobs and 1 link at a time (lead ruling D10): legion has 16 GB and other lanes build too.
set_property(GLOBAL PROPERTY JOB_POOLS nuqta_compile=2 nuqta_link=1)
set(CMAKE_JOB_POOL_COMPILE nuqta_compile)
set(CMAKE_JOB_POOL_LINK nuqta_link)

# KJB patch: as :taglib, -O3 with LTO, hidden symbols, sections for --gc-sections, and 16 KB pages (NDK r27.1 does not
# align to them by itself). The host build (gate h, KJB's parity tests) keeps -O3 only: no LTO, no Android linker flags.
set(CMAKE_C_FLAGS "${CMAKE_C_FLAGS} -O3 -fvisibility=hidden -fdata-sections -ffunction-sections")
set(CMAKE_CXX_FLAGS "${CMAKE_CXX_FLAGS} -O3 -fvisibility=hidden -fdata-sections -ffunction-sections")
if (ANDROID)
    set(CMAKE_C_FLAGS "${CMAKE_C_FLAGS} -flto -fomit-frame-pointer")
    set(CMAKE_CXX_FLAGS "${CMAKE_CXX_FLAGS} -flto -fomit-frame-pointer")
    set(CMAKE_SHARED_LINKER_FLAGS "${CMAKE_SHARED_LINKER_FLAGS} -flto -Wl,--exclude-libs,ALL -Wl,--gc-sections -s -Wl,--pack-dyn-relocs=android -Wl,--build-id=none -Wl,-z,max-page-size=16384")
else()
    set(CMAKE_SHARED_LINKER_FLAGS "${CMAKE_SHARED_LINKER_FLAGS} -Wl,--exclude-libs,ALL -Wl,--gc-sections")
endif()
set(CMAKE_VISIBILITY_INLINES_HIDDEN YES)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

# llama.cpp b13171 as design D pins it: static, CPU only, no common/, curl, OpenSSL, tests, tools or server; mtmd built
# on its own. On the phone: no native tuning, armv8.2-a with dotprod (Nuqta.supported checks it before any load); on the
# host: GGML_NATIVE, as models-eval/hostjni's scored build.
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
if (ANDROID)
    set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
    set(GGML_CPU_ARM_ARCH "armv8.2-a+dotprod" CACHE STRING "" FORCE)
else()
    set(GGML_NATIVE ON CACHE BOOL "" FORCE)
endif()
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
set(GGML_CPU_KLEIDIAI OFF CACHE BOOL "" FORCE)
set(LLAMA_OPENSSL OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_APP OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_MTMD ON CACHE BOOL "" FORCE)
set(MTMD_VIDEO OFF CACHE BOOL "" FORCE)

# KJB patch: the build names b13171's commit, not KJB's own git commit, which llama.cpp's and ggml's CMake files would
# read from the repository they sit in. llama.cpp hands LLAMA_BUILD_COMMIT to ggml, which runs git only when GIT_EXE is true.
set(LLAMA_BUILD_NUMBER 13171)
set(LLAMA_BUILD_COMMIT "88405c1afe4557e6e90e078650d94d61a3a568aa")
find_program(NUQTA_NO_GIT true REQUIRED)
set(GIT_EXE OFF CACHE STRING "" FORCE)
set(GIT_EXECUTABLE ${NUQTA_NO_GIT} CACHE FILEPATH "" FORCE)

add_subdirectory(llama.cpp)

add_library(nuqta SHARED nuqta_jni.cpp)
target_compile_features(nuqta PRIVATE cxx_std_17)
if (ANDROID)
    target_link_libraries(nuqta PRIVATE mtmd llama ggml android log)
    add_custom_command(TARGET nuqta POST_BUILD
            COMMAND ${CMAKE_OBJCOPY} --remove-section .comment --remove-section .note --strip-debug $<TARGET_FILE:nuqta>)
else()
    find_package(JNI REQUIRED)
    target_include_directories(nuqta PRIVATE ${JNI_INCLUDE_DIRS})
    target_link_libraries(nuqta PRIVATE mtmd llama ggml)
endif()
