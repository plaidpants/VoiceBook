# VoiceBook

An Android ebook reader (EPUB, Word .docx and plain text — chapter headings written as plain lines,
like "Chapter 1", "PART TWO" or "XII", become chapters) that reads books aloud with on-device neural
text-to-speech. Everything runs on the phone: no account, no cloud, no telemetry.

## Speech engines

| Engine | Size | Runtime | License of the model |
|---|---|---|---|
| Kokoro-82M (53 voices) | ~330 MB | sherpa-onnx (espeak-ng phonemizer) | Apache 2.0 |
| Supertonic 3 | ~123 MB | sherpa-onnx | MIT + OpenRAIL-M |
| Phonon 31M (17 voices) | ~63 MB | ONNX Runtime (`onnx-community/phonon-31m-en-ONNX`) | Apache 2.0 |
| Phonon 40M (17 voices) | ~80 MB | Gradium's `libptts_ffi.so` via JNA | CC BY-NC 4.0 (gated) |
| Chatterbox Nano (11 voices + your own clips) | ~570 MB | ONNX Runtime (community conversion) | MIT |
| KittenTTS nano / mini | ~63 / ~70 MB | sherpa-onnx | Apache 2.0 |
| Piper LibriTTS-R (904 voices) | ~82 MB | sherpa-onnx | MIT model, CC BY 4.0 voices |
| Pocket TTS (voice cloning) | ~98 MB | sherpa-onnx | CC BY 4.0 |
| Android System TTS | — | platform | — |

Models are downloaded inside the app (Voice Settings) and are not part of this repository; each
can also be imported from a file downloaded on a PC. Synthesis runs a few sentences ahead of
playback so short sentences buffer time for long ones. A *pause between sentences* slider is saved
per engine.

**KittenTTS mini** comes from this repository's
[`models` release](https://github.com/plaidpants/VoiceBook/releases/tag/models): sherpa-onnx ships it
dynamically quantized to int8, which sounds grainy, so it was converted back to fp32 with
[`tools/dequant.py`](tools/dequant.py) (also about twice as fast on a phone).

**Phonon 40M** is gated on Hugging Face: accept the terms at
<https://huggingface.co/gradium/phonon-40m-en> while logged in, create a *Read* access token, and
paste it into the app when downloading. The model is non-commercial (CC BY-NC 4.0).

**Hugging Face token:** a token that worked is remembered on the phone only (app-private storage,
excluded from backups) so the same one can be reused for Stable Audio; *Forget it* removes it.

**Chatterbox Nano** is heavy for a phone CPU; mid-range phones may not keep up in real time.

## Character voices

The book's dialogue is analysed to find who is speaking and whether they're male or female, and each
character gets their own voice (Kokoro, Supertonic, both Phonons and Android System TTS). Casting is
automatic, any character can be given a specific voice, and *Recast* reshuffles the whole cast.
Supertonic gets extra voices by blending pairs of its built-in ones, and lighter / deeper pitch
variants add more variety for big casts.

## Background ambience and room acoustics

All optional, each with its own switch in Voice Settings.

- **Ambience:** word rules read the narration (not the dialogue) and find the setting — rain, wind,
  sea, storm, river, forest, fire, night, cave, tavern. A quiet matching sound plays under the voice,
  crossfades between scenes and dips while words are spoken. Silent where nothing is clear.
- **Room acoustics:** the kind of space (outdoors, small room, room, hall, theater, church, cave) adds
  matching reverb to the voice, narrator included.
- The setting and room for the page you're looking at are shown under the page slider, so you can
  see them while scrubbing through the book.
- Your own sounds: add a recording from the phone (MP3, M4A, OGG, WAV…, up to a minute, looped) and
  choose it for any scene; no AI model needed.
- Got a scene wrong? Tap that label to choose the sound for the scene being read: automatic, none,
  any built-in sound or any AI sound you've made. The choice is remembered for that book (✎).

### AI background sounds (Stable Audio Open Small)

Optional, ~1.1 GB, Stability AI Community License (gated: accept the terms on
<https://huggingface.co/stabilityai/stable-audio-open-small> and download with your token, or import
the four files). It makes a recorded-sounding loop for each scene, once, in the background, and
keeps it (~1 MB each); the built-in sound plays until it's ready. Runs on the CPU with LiteRT —
about 20–60 s per sound on a Snapdragon 865. In settings you can hear each of the book's sounds
(the loop plays twice), make missing ones, and *Remake* one you don't like (a different take).
New sounds can be about 8, 17 or 25 s long: longer ones join 1–3 takes, so they repeat less but
take that many times longer to make — worth raising as phones get faster.

### Smart scenes (Qwen3 4B via llama.cpp)

Optional, ~2.5 GB, Apache 2.0, from <https://huggingface.co/ggml-org/Qwen3-4B-GGUF> (no token; the
download resumes if cut off). The book is cut into sections of about 3,000 words (at paragraph and
scene breaks); for sections the word rules leave empty, a small language model reads a word cloud
of the section and a few narration passages, names the kind of place (a kitchen, a
ship's deck, a factory floor…) and what it sounds like, and that becomes an AI sound. Each book is
read once in the background at low priority (about 25 s per section on a Snapdragon 865); answers
are kept per book and the model's ~3 GB of memory is freed when it's done. 64-bit phones only.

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

The app is built for `arm64-v8a`, `armeabi-v7a` and `x86_64`; Phonon 40M and smart scenes are
available on `arm64-v8a` and `x86_64` only.

Smart scenes use native code: install **NDK (Side by side)** and **CMake 3.22.1** from Android
Studio's SDK Manager. The first build downloads llama.cpp (a fixed commit) and compiles it, which
takes several minutes; later builds are cached.

To commit, `.\commit.bat` stages everything, refuses private files (local.properties, keystores,
tokens, the `ANDROID_SERIAL` device) and commits; it uses `.git\COMMIT_MSG.txt` as the message when
that file exists. `-NoPush` commits without pushing.

## Third-party components

See [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md). Bundled binaries: the sherpa-onnx AAR
(`app/libs`, Apache 2.0) and `libptts_ffi.so` (`app/src/main/jniLibs`, MIT OR Apache-2.0).
llama.cpp (MIT) is fetched and compiled at build time; LiteRT (Apache 2.0) comes from Maven.
