# VoiceBook

An Android ebook reader (EPUB, Word .docx and plain text) that reads books aloud with on-device neural
text-to-speech. Everything runs on the phone: no account, no cloud, no telemetry.

## Speech engines

| Engine | Size | Runtime | License of the model |
|---|---|---|---|
| Kokoro-82M (53 voices) | ~330 MB | sherpa-onnx (espeak-ng phonemizer) | Apache 2.0 |
| Supertonic 3 | ~123 MB | sherpa-onnx | MIT + OpenRAIL-M |
| Phonon 31M (17 voices) | ~63 MB | ONNX Runtime (`onnx-community/phonon-31m-en-ONNX`) | Apache 2.0 |
| Phonon 40M (17 voices) | ~80 MB | Gradium's `libptts_ffi.so` via JNA | CC BY-NC 4.0 (gated) |
| Chatterbox Nano (11 voices) | ~570 MB | ONNX Runtime (community conversion) | MIT |
| Android System TTS | — | platform | — |

Models are downloaded inside the app (Voice Settings) and are not part of this repository.
Synthesis runs a few sentences ahead of playback so short sentences buffer time for long ones.

**Phonon 40M** is gated on Hugging Face: accept the terms at
<https://huggingface.co/gradium/phonon-40m-en> while logged in, create a *Read* access token, and
paste it into the app when downloading. The token is used only for that download and is not stored.
The model is non-commercial (CC BY-NC 4.0).

**Chatterbox Nano** is heavy for a phone CPU; mid-range phones may not keep up in real time.

## Building

Requirements: Android Studio (or JDK 17 + Android SDK 35). Open the folder in Android Studio and
run, or from a terminal:

```powershell
.\build.bat              # assembleDebug
.\build.bat -Test        # also run unit tests
.\build.bat -Install     # build and install with adb
```

`-Install` uses the device in the `ANDROID_SERIAL` environment variable (or `-Device <serial>`);
with a single device connected neither is needed. Set `ANDROID_STUDIO_JBR` if Android Studio's
JDK is not in the default location. On macOS/Linux use `./gradlew assembleDebug`.

The app is built for `arm64-v8a`, `armeabi-v7a` and `x86_64`; Phonon 40M is available on
`arm64-v8a` and `x86_64` only.

## Third-party components

See [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md). Bundled binaries: the sherpa-onnx AAR
(`app/libs`, Apache 2.0) and `libptts_ffi.so` (`app/src/main/jniLibs`, MIT OR Apache-2.0).
