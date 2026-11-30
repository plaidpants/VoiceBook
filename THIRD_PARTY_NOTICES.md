# Third-party notices

## xn-ptts (Phonon runtime) — used for Phonon 40m
- Source: https://github.com/gradium-ai/xn-ptts, commit `e5110afd3ead725c940b6411eec4985fb8b111aa`
- License: MIT OR Apache-2.0
- `app/src/main/jniLibs/*/libptts_ffi.so` is the build of that commit packaged in
  enoky/AndroidTTS v0.3.0 (MIT), built by xn-ptts's `android/build.sh`.
- `app/src/main/java/com/voicebook/reader/tts/ptts/PhononTTS.kt` is xn-ptts `android/PhononTTS.kt`.

## Phonon 40m weights
- https://huggingface.co/gradium/phonon-40m-en — CC BY-NC 4.0 (non-commercial). Gated: downloaded
  at runtime with the user's own Hugging Face token after they accept the terms. Not bundled.

## Phonon voice catalog
- https://huggingface.co/gradium/phonon-voices — downloaded at runtime; the catalog's own terms.

## Chatterbox reference clips (assets/chatterbox_voices)
- Rendered with Kokoro-82M (Apache 2.0) via sherpa-onnx.

## llama.cpp — used by the smart scene reader
- Source: https://github.com/ggml-org/llama.cpp, commit `f6d944f6d5d3fd08e21414811d592a68d1f2c558`
  (fetched and compiled by `app/src/main/cpp/CMakeLists.txt`; not stored in this repo)
- License: MIT

## LiteRT (TensorFlow Lite) — runs Stable Audio Open Small
- `com.google.ai.edge.litert:litert` from Maven — Apache 2.0

## Models downloaded at runtime (none are bundled)
- Stable Audio Open Small — Stability AI Community License. Gated: downloaded with the user's own
  Hugging Face token after they accept the terms (or imported from files the user downloaded).
- Qwen3-4B, 4-bit GGUF (https://huggingface.co/ggml-org/Qwen3-4B-GGUF) — Apache 2.0.
- KittenTTS mini fp32 (this repo's "models" release) — KittenML's KittenTTS mini (Apache 2.0) as
  packaged by sherpa-onnx, dequantized from int8 to fp32 with `tools/dequant.py`; otherwise unchanged.
- KittenTTS, Piper (LibriTTS) and Pocket TTS — the sherpa-onnx packaged models; see each model's
  page for its terms.
