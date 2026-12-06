> **Archived development evidence:** Results and environment descriptions in this document belong to the recovered source package. They were not rerun or independently confirmed during this repository import. Reproduction instructions may require dependencies and model files that are not included.

# Voice Lab 0.1.1: analysis-exit update

## Report and scope

The user reported an abrupt app exit **after recording, during voice analysis/registration** on a Galaxy S26 Ultra. No phone crash log was available when this update was built. The exact device cause is therefore not confirmed.

The previous build used ONNX Runtime Android 1.23.2. Official runtime issue #27282 describes ARM instruction-support detection problems in that release, and the maintainer discussion for the speech project issue #3490 confirms Android Maven 1.24.3 works where 1.23.2 crashes on affected Snapdragon devices. This is a concrete compatibility fix candidate, not proof that the user's exit had the same cause.

Primary references:

- https://github.com/microsoft/onnxruntime/issues/27282
- https://github.com/k2-fsa/sherpa-onnx/issues/3490
- https://developer.android.com/reference/android/app/ApplicationExitInfo

## Changes

1. Runtime changed from **1.23.2 to 1.24.3**, using official Maven binaries.
2. New voice registration accepts a complete **1–6 second** reference. The UI recommends 3–5 seconds and offers a short exact script. Long inputs are rejected before native engine construction; no audio is silently cropped or separately encoded and concatenated.
3. The recorder stops at six seconds. Existing saved profiles keep their compatible format and may still be selected.
4. Registration now persists the draft and distinct progress checkpoints before model loading and native execution.
5. A bounded private diagnostic journal records internal stages and memory samples. After a process restart, Android ApplicationExitInfo can distinguish reported native/Java crashes, explicit low-memory exits and other reasons. SIGKILL alone is not classified as proven low-memory termination. No transcript/audio is uploaded.
6. Package, signing key, model revision, model directory and saved voice-profile format remain unchanged. The update uses versionCode 2 and requires no model redownload when existing files verify.

## Artifact verification

- `assembleDebug` and `lintDebug`: passed. Lint: **0 errors**, 11 warnings.
- Package: `kr.happycall.voicelab`, version 0.1.1, code 2; ARM64, minSdk 31, compile/target 36.
- APK signature verified and certificate SHA-256 matches 0.1.0: `059a7d71317de8a637c033d77a6af478a5df9d2d3fae32e9c82073e779cb55c5`.
- Both APK native libraries match byte-for-byte the official 1.24.3 Android AAR. All ELF PT_LOAD alignments are 0x4000; APK ZIP alignment also passes 16 KiB checks.
- APK size: 26,531,029 bytes.
- APK SHA-256: `14a81e8aab55a906d1fe9df9c4ccebb8946bd9491450de3cf14e5e20ef3bb503`.
- Full structured results: `verification/release-checks-0.1.1.json`.

## Tests performed for this update

- **9 registration length boundary checks** passed, including exact 1-second and 6-second boundaries and one sample beyond the maximum.
- **16 diagnostic interpretation/privacy checks** passed, including SIGILL, SIGKILL versus explicit LOW_MEMORY, user/update exits, unknown codes, exception-message exclusion and UTF-8 process-state byte bounds.
- With desktop ONNX Runtime **1.24.3**, an actual 6-second encoder input produced 75 valid frames.
- With a complete 4.32-second reference, actual encoder → Korean text generation → cached decoder produced 54 reference frames and a 3.58-second, mono 24 kHz PCM16 WAV (46 generated frames; EOS reached; not truncated). Reference codes matched the older runtime exactly. Output signal measurements also matched the baseline fixture.
- A second native generation was cancelled and its partial output removed. The observed 2 ms cancel latency is a host measurement, not a phone guarantee.
- Host inference and memory evidence: `verification/encoder-registration-0.1.1.json` and `tests/ENCODER_REGISTRATION_CHECKS.md`.

The independent tokenizer, audio/profile and download boundary checks from 0.1.0 remain documented in `VERIFICATION-0.1.0.md`. Those unchanged utility suites were not all rerun solely for this release.

## Memory observations and limits

Separate Linux processes showed the old runtime encoder's observed RSS increasing from 571,248 KiB at 4.32 seconds to 1,429,568 KiB at 20 seconds. The updated runtime's six-second encoder test peaked at 776,444 KiB; the complete synthesis process peaked at 1,582,420 KiB. These are sampled host process measurements, not handset memory bounds. The six-second fixture repeated reference data solely for load measurement.

The shorter-reference guard reduces exposure to long-reference allocation spikes. The runtime upgrade addresses a separately documented ARM dispatch bug. Neither establishes the cause of this user's failure without device evidence.

No physical S26 or Android emulator was executed. Android ARM dispatch, microphone/MediaCodec/MediaPlayer/SAF behavior, actual exit-history availability, heat, speed, pronunciation and voice similarity still require the user’s handset test. Host x86_64 inference cannot reproduce or rule out an ARM-specific SIGILL.

## Next device test

Install the APK over 0.1.0 without removing app data. Select **짧은 예문으로 새 녹음 준비**, read the short displayed sentence in 3–5 seconds, stop and analyze. If the process exits again, reopen the app and use **진단 정보 복사** to retrieve the retained step and OS exit reason. Do not claim successful resolution until this device path is observed.
