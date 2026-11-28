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
