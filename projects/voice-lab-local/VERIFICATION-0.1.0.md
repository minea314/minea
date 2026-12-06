> **Archived development evidence:** Results and environment descriptions in this document belong to the recovered source package. They were not rerun or independently confirmed during this repository import. Reproduction instructions may require dependencies and model files that are not included.

# Voice Lab 0.1.0 verification

## Built Android artifact

- Package: `kr.happycall.voicelab`; Android API 31+, ARM64 only; compile/target 36.
- Built with Gradle 8.13, AGP 8.13.2, JDK 21, Build Tools 36.0.0.
- `assembleDebug`: passed. `lintDebug`: passed with **0 errors**, 10 warnings.
- Remaining lint warnings concern ChromeOS x86 support, backup metadata recommendations, allocatable-space API advice, and Korean-only UI string localization. This prototype deliberately targets the user's ARM64 phone.
- Android APK signature: verified; full certificate data is in `verification/release-checks.json`.
- APK ZIP 16 KiB page alignment: passed with `zipalign -c -P 16 4`.
- Both ARM64 ONNX Runtime 1.23.2 native libraries were inspected; every ELF PT_LOAD segment uses alignment 0x4000.
- APK size: 19,888,665 bytes.
- APK SHA-256: `3c3d353464fb35a9306bf067c844c93aeb184483069b141fcb4d8a5e51f42d28`.

## Real native inference

Using the same independently written Java inference classes with the matching desktop ONNX Runtime 1.23.2 library on Linux CPU:

- 4.32-second official demonstration reference encoded to 54 frames.
- Korean target: “안녕하세요. 수리 후 사용은 괜찮으신가요?”
- 46 generated acoustic frames, EOS reached, no frame-budget truncation.
- Valid 24 kHz mono PCM16 WAV, 3.58 seconds, 85,920 samples, peak 0.6223, RMS 0.0874, no clipping.
- First synthesis took 11.40 seconds including loading the synthesis models **on that host**, not a Samsung phone.
- A second active native generation cancelled in 6 ms in that run and removed incomplete output. Session construction cancellation can wait until the current model load finishes.
- Demo reference, derived profile and output voice are internal verification inputs/results and are not bundled as the user's voice.

## Focused verification

- 114 tokenizer cases exactly matched Hugging Face tokenizers 0.21.4, including Korean conditioning, mixed scripts, whitespace and added tokens.
- 20 audio/profile checks passed: WAV roundtrip, 48→24 kHz anti-aliased resampling, duration/truncation bounds, cancellation, exact Korean transcript and code validation.
- 27 downloader checks passed, including an actual tiny HTTPS resume, exact final SHA, invalid ranges, cold tamper rejection, cancellation and atomic replacement.
- Test sources and reproduction notes are included under `tests/` and `tools/`.
- The Gradle JUnit task currently has no test sources; the checks above are explicit host Java programs, not Android instrumentation tests.

## UI integration reviewed

Background jobs use one serial executor. The UI requests cancellation instead of closing active native sessions concurrently. Reference profile/WAV save failure rolls back the new profile. Recording is cancelled when the screen is left to avoid pairing a partial clip with a full transcript. Document-picker results wait for startup validation and Activity state restoration; completed outputs, draft text and selected voice persist. Network timeouts are distinguished from user cancellation. No fake/default TTS fallback is used.

## Limits

No physical Android device or emulator was used. This confirms a buildable/signable package and a real model pipeline on the host. It does not certify Android microphone/MediaCodec/MediaPlayer/SAF behavior, S26 latency or heat, Korean intelligibility, or similarity to the user's own voice. Those are the intended handset tests for this APK.
