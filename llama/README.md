# :llama, vendored for KJB's Arabic page reader

Nuqta-Arabic-OCR runs on llama.cpp here, in `libnuqta.so`, for the reading process only
(lyrify-bench `handoff/readalong/reader-design-s3-final.md` D). What is here, and where it came from:

- `src/main/cpp/llama.cpp/`: llama.cpp tag b13171, from the release source tarball
  https://github.com/ggml-org/llama.cpp/archive/refs/tags/b13171.tar.gz (40,689,219 B, SHA-256
  `87436fb8d5c089eb4949cb6cc5374108dfb30617b9f57cf4f886295cc4133499`), MIT License, Copyright The ggml authors
  (`src/main/cpp/llama.cpp/LICENSE`). Kept: the root `CMakeLists.txt`, `LICENSE`, `licenses/`, `cmake/`, `include/`,
  `src/`, `ggml/` with only the ggml core and the CPU backend (`ggml/src/ggml-cpu/`), `tools/mtmd/` and `vendor/`.
  Left out: tests, examples, the server, `common/`, every other ggml backend (BLAS, CANN, CUDA, HIP, Hexagon, Metal,
  MUSA, OpenCL, OpenVINO, RPC, SYCL, Vulkan, WebGPU and the rest) and `vendor/cpp-httplib/`. Every kept file is
  byte-equal to the tarball's (lyrify-bench `handoff/readalong/s3b-vendor-check.py` checks it); nothing in it is
  changed. Pinned because mtmd's API changes between tags: moving to another tag re-runs the host re-score and the
  parity test.
- What the build compiles in from `vendor/`, with its own terms: stb_image 2.34 (Sean Barrett, public domain or MIT,
  `vendor/stb/stb_image.h`), miniaudio 0.11.26 (David Reid, public domain or MIT-0,
  `vendor/miniaudio/miniaudio.h`), xxHash 0.8.3 (Yann Collet, BSD 2-Clause, `vendor/hash/xxhash/LICENSE`), SHA-1
  (Steve Reid, public domain), SHA-256 (Igor Pavlov, based on Wei Dai's Crypto++, public domain) and rotate-bits
  (William Casarin, MIT, `vendor/hash/rotate-bits/LICENSE.md`).
  `vendor/nlohmann/` (MIT, `licenses/LICENSE-jsonhpp`) and `vendor/sheredom/` (public domain) are kept because the
  CMake files name them, and nothing compiled includes them.
- Parts of llama.cpp with notices of their own, compiled in: YaRN (`ggml-cpu/ops.cpp`), Arm Optimized Routines
  (`ggml-cpu/vec.h`), Pillow's resampling (`tools/mtmd/mtmd-image.cpp`), ggllm.cpp's BPE tokenizer
  (`src/llama-vocab.cpp`) and the Unicode Character Database tables (`src/unicode-data.cpp`). The root `NOTICE` and the
  app's Licences page list each one with its licence text.
- Kept but never built, so none of it ships: `ggml/src/ggml-cpu/kleidiai/`, `llamafile/`, `spacemit/`, the other
  architectures under `arch/` (loongarch, powerpc, riscv, s390, wasm, x86) and `cmake/`; the mtmd command-line tools
  and tests (`tools/mtmd/mtmd-cli.cpp`, `deprecation-warning.cpp`, `mtmd-helper-video-ffmpeg.cpp`, `legacy-models/`,
  `tests/`, `tests.sh` and the test media); and the root `cmake/` helpers the build does not include, among them
  `download-models.cmake`. `ggml/src/ggml-cpu/amx/` is compiled, but all of it is x86 only, so arm64 gets none of it.
- `src/main/cpp/nuqta_jni.cpp`, `src/main/cpp/CMakeLists.txt`, `src/main/java/app/lyrify/llama/`, `build.gradle.kts`,
  `consumer-rules.pro`: KJB's own, under KJB's licence.

KJB's choices, each marked "KJB patch" in the code:

- `nuqta_jni.cpp`: no C++ exception crosses JNI; text crosses JNI only as complete UTF-8 sequences, as bytes Kotlin
  decodes; a pending Java exception is checked after each call into Kotlin.
- `CMakeLists.txt`: as `:taglib`, `-O3` with LTO, hidden symbols, `--gc-sections`, stripped, and
  `-Wl,-z,max-page-size=16384`; CPU target `armv8.2-a+dotprod`; no OpenMP, llamafile, KleidiAI, OpenSSL or `common/`;
  the build names b13171's commit (`88405c1afe4557e6e90e078650d94d61a3a568aa`) and never runs git; at most 2 compile
  jobs and 1 link at a time.
- `build.gradle.kts`: NDK 27.1.12297006, CMake 3.22.1, arm64-v8a only, and `checkReleaseLoadAlignment` (shared with
  `:taglib` from `buildSrc`), which fails every release build unless each LOAD segment of `libnuqta.so` is aligned to
  16 KB or more.

The thread choice (the fast cores, at 75% or more of the highest max frequency, 2 to 6) and the reader's strip cuts
come from the Nuqta app (https://github.com/SalahAlHaismawi/nuqta-ocr at 7993ea46, Apache License 2.0); `NOTICE`
credits it. The Nuqta model
files are downloaded by the app, never vendored here.

The host JNI tests (`NuqtaCancelTest`, `NativeYieldTest`) run only when a gate passes `-PnuqtaHost` with a
`libnuqta.so` built for that machine; lyrify-bench `handoff/readalong/s3b-gate-h.sh` builds it and runs them.
