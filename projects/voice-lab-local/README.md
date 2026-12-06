# Voice Lab Local — reference-voice speech synthesis

**Android prototype · recovered source version 0.1.4 · Java · Android 12+ / ARM64**

Voice Lab explores generating new Korean speech from a short reference recording and its transcript, with inference on the phone after the model files are downloaded. It is a separate app from HappyCall Local.

**한국어:** 짧은 본인 녹음과 정확한 대본을 등록한 뒤 새 한국어 문장을 합성하는 Android 실험 앱입니다. 속도·음높이·끝부분 높이 보정과 분위기 프리셋을 제공하며, 모델 재학습이나 실시간 전화 연결 기능은 아닙니다.

## What is implemented

- Record a short reference or import an audio file, review it, and save a voice profile containing its transcript and reference codes. New registration is limited to 1–6 seconds.
- Download pinned M5-TTS ONNX model files with size and SHA-256 checks and resumable transfers. The model catalog describes about 1.40 GB of files; weights are not committed.
- Run reference encoding and text-conditioned synthesis through ONNX Runtime on CPU, producing 24 kHz mono PCM16 WAV audio. The implementation includes BPE tokenization, memory-mapped embeddings, cancellation, and reuse of one reference decoder prefix.
- Compare and export generated audio. Adjust speed (0.80–1.30×), pitch (−3 to +3 semitones), and experimental end lift (0–1.5 semitones) using Sonic post-processing.
- Apply named presets such as friendly, bright, calm, and fast. These presets combine audio-control values; they do not instruct the model to understand or generate emotions.
- Display generation timings and local crash diagnostics. The app requests microphone and Internet permissions; network code is used to fetch model files. Reference recordings and transcripts are kept in app-private storage.

## Scope and limitations

Voice registration extracts reference audio codes. It does **not** train model weights or produce an RVC model. The app generates a complete utterance before playback; it is not a streaming voice agent, system TTS service, or telephone audio integration. Voice similarity, pronunciation, latency, memory use, and thermal behavior need device testing. New synthesis text is limited to 200 characters, with an acoustic-frame limit of roughly 40 seconds of generated audio.

End lift is a waveform effect over the final portion of the audio, not linguistic prosody correction. Mood labels describe parameter combinations rather than validated emotional synthesis.

## My contribution and AI assistance

I defined the practical workflow and controls, supplied real-device feedback on recording/analysis failures and successful synthesis, and requested iterative improvements to speed, pitch, and presentation. Coding and debugging were AI-assisted. Upstream model weights, ONNX Runtime, and Sonic are third-party components; this portfolio does not present them as my own models or libraries.

The earlier conversation records a successful synthesis test on the user's device. That is narrower than verification of every feature in this recovered 0.1.4 source.

## Build

Use JDK 17+ (the archived development setup used JDK 21), Android SDK platform 36, and Build Tools 36.0.0. The included wrapper selects Gradle 8.13; the Android Gradle Plugin is 8.13.2 and ONNX Runtime Android is pinned to 1.24.3.

```sh
./gradlew :app:assembleDebug
```

Output: `app/build/outputs/apk/debug/app-debug.apk`. Configure `ANDROID_HOME` or an untracked `local.properties` with `sdk.dir`. The first build needs access to the dependency repositories. Model files are acquired in the app, not during compilation.

Custom development signing configuration and its key have been removed. Debug builds use the normal Android-generated local debug identity; release builds require your own signing configuration. A newly signed APK may not install over the original test APK. Uninstalling the old app removes its app-private models and voice profiles, so export any needed audio first.

## Evidence and verification status

The original package contains host checks, model experiments, and release reports in `tests/`, `tools/`, `verification/`, and `VERIFICATION*.md`. These are explicitly marked **historical**. Their APK hashes, signing identities, timings, and pass counts refer to earlier development artifacts.

For this repository import, the source/build configuration and packaged file types were reviewed; JSON and XML were parsed; custom signing dependencies were removed. **No Android build, Java test suite, model inference, or device test was rerun:** this environment has no Android SDK or Java compiler. This documentation does not convert historical results into current verification.

Existing standalone tests can be reproduced with a JDK. For example, the DSP checks do not need an Android device or model weights:

```sh
mkdir -p build/effects-checks
javac -d build/effects-checks \
  app/src/main/java/kr/happycall/voicelab/WavSink.java \
  app/src/main/java/kr/happycall/voicelab/VoiceAudioEffects.java \
  app/src/main/java/kr/happycall/voicelab/audio/Sonic.java \
  tests/VoiceAudioEffectsChecks.java
java -cp build/effects-checks kr.happycall.voicelab.VoiceAudioEffectsChecks \
  build/effects-fixtures
```

Use a fresh output directory for generated fixtures. See [the test notes](tests/AUDIO_EFFECTS_TESTS.md) for the original test scope and optional model-output fixture.

## Source map and provenance

- `app/src/main/java/kr/happycall/voicelab/`: UI, reference profiles, model loading, synthesis, audio processing, and diagnostics.
- `app/src/main/assets/model-catalog.json`: pinned external model files and integrity metadata.
- `app/src/main/assets/licenses/`: dependency licenses and attribution, including the vendored Sonic Java implementation.
- [Archived original README](docs/original-README.md): detailed Korean development notes, with old signing instructions sanitized.

No personal recordings, generated voice samples, model weights, API credentials, or signing keys are included. Phone-like strings in test fixtures are synthetic test inputs and are retained so tokenizer expectations remain reproducible.

References: [M5-TTS model](https://huggingface.co/ASLP-lab/M5-TTS-50M-ONNX), [M5-TTS project](https://github.com/ASLP-lab/M5-TTS), [ONNX Runtime](https://github.com/microsoft/onnxruntime), [Sonic](https://github.com/waywardgeek/sonic). Consult their current terms before obtaining or redistributing their artifacts.
