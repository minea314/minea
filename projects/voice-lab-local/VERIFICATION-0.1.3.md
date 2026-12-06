> **Archived development evidence:** Results and environment descriptions in this document belong to the recovered source package. They were not rerun or independently confirmed during this repository import. Reproduction instructions may require dependencies and model files that are not included.

# Voice Lab 0.1.3: voice controls and repeated-synthesis optimization

## User observation and scope

The user confirmed that synthesis works in 0.1.2 on their Galaxy S26 Ultra, then requested speaking-speed and pitch controls because the ending sounds as if it drops, and asked whether generation can become faster in the eventual HappyCall app.

No user audio was supplied for this turn. The cause of the perceived ending drop has not been diagnosed; pitch, cadence and volume are different properties. The experimental ending effect is therefore optional and off by default.

## Delivered behavior

- Independent speaking speed: 0.80–1.30 times, step 0.05.
- Global pitch: -3 to +3 semitones, step 0.5.
- Experimental ending lift: 0–1.5 semitones, step 0.25, smoothly applied over the final 35% of the original audio.
- Neutral settings return the original WAV byte-for-byte.
- Every adjustment starts from the retained raw synthesis, avoiding accumulated transformations.
- The processed WAV is used for both playback and export. Android MediaPlayer does not apply a second speed/pitch transformation.
- A separate button plays the unmodified synthesized original; the reference recording remains separately playable.
- Controls are remembered and apply to newly generated speech. A previous 0.1.2 saved synthesis migrates as the raw source.
- Applying controls does not rerun the neural model. Partial or cancelled adjustments are not published, and previous completed files are retained.
- WAV processing is limited to original 24 kHz mono PCM16, up to 40 seconds. The separate output bound allows 51 seconds for slow playback.

Sonic Java is included under Apache-2.0 with upstream copyright and an explicit package-relocation notice. Its pinned revision is `b93885dcb70aae50c6f76b0fe4e0868f029a077e`. No new native library or network endpoint is used for effects.

## Targeted audio verification

**52 checks passed**, covering independent speed and pitch, original identity, gradual ending lift, valid bounds, maximum-length output, cancellation, temporary cleanup and preservation of an existing output. A 4-second 180 Hz fixture was independently measured:

| Setting | Duration | Measured frequency |
|---|---:|---:|
| 0.80 times, unchanged pitch | 5.004 s | 180.09 Hz |
| 1.30 times, unchanged pitch | 3.073 s | 179.87 Hz |
| Normal speed, +3 semitones | 4.001 s | 214.16 Hz |
| Normal speed, -3 semitones | 3.995 s | 151.30 Hz |
| 1.20 times, +1.5 semitones | 3.332 s | 196.24 Hz |

The maximum 40-second fixture at 0.80 times with pitch/ending controls produced 49.909 seconds. The gradual ending test rose from approximately 180 Hz to 195.60 Hz without a large sample discontinuity. Its length was 3.939 seconds, about 61 ms shorter than the unmodified 4 seconds. The changing-pitch mode may slightly change duration and timbre; it is not semantic or automatic prosody correction.

The actual internal M5-TTS screenshot-target WAV was processed at 1.10 times, +0.5 semitones and an additional +0.5 at the end. It produced a valid 5.191-second WAV, peak 0.42233, RMS 0.05099 and zero clipped samples, while preserving the original. Observed effect processing was approximately 19 ms on the development host, not a phone measurement. Signal checks do not establish perceptual naturalness or similarity to the user.

Evidence and reproduction: `tests/AUDIO_EFFECTS_TESTS.md`, `tests/VoiceAudioEffectsChecks.java`, `verification/audio-effects-0.1.3.json`.

## Generation optimization and timing

Previous versions already reused the tokenizer, embeddings and model sessions while the activity remained alive. This is not presented as a new speed improvement.

The new optimization retains one voice's decoder state after its complete 16-frame reference chunks. For a 54-frame reference, 48 reference frames can be reused. All later chunk boundaries, offsets, sampling, reference context and model calculations are preserved. A changed reference, voice registration, engine closure or generation exception releases the single cached entry.

Stage timings expose model preparation, text-to-code generation and codec/WAV work. The UI additionally measures engine-constructor and overall generation time. Audio post-processing is displayed separately.

A host run with the actual pinned models, four CPU threads, the exact screenshot sentence and the official internal 4.32-second reference observed:

| Mode | Model preparation | Code generation | Codec/WAV | Total |
|---|---:|---:|---:|---:|
| Cold load | 6.631 s | 5.141 s | 6.139 s | 17.911 s |
| Existing warm behavior, no reference cache | less than 0.001 s | 4.612 s | 4.976 s | 9.588 s |
| Warm sessions and new reference cache | less than 0.001 s | 4.984 s | 3.394 s | 8.378 s |

These are individual host observations, not stable benchmark averages or S26 estimates. The new cache retained 3,834,496 bytes of tensor payload (about 3.66 MiB), excluding runtime overhead and the small copied key. This comparison does not promise a fixed speedup.

All three outputs were byte-identical, including to the 0.1.2 baseline: 73 frames, 5.74 seconds, WAV SHA-256 `ab7b0c81824d6a7d47481a883c27a091235e7563522f9665dcffbdcbfc2e687f`.

Actual native tests also covered reference lengths 15, 16, 17, 32, 35 and 54 frames, same-sized changed-reference invalidation, cancellation cleanup and successful deterministic restart. Cached and uncached WAV bytes matched in every covered case.

Evidence and reproduction: `tests/PERFORMANCE_TESTS.md`, `tests/EnginePerformanceChecks.java`, `verification/performance-0.1.3.json`.

## Integration review

A separate read-only review checked raw/processed file ownership, default restoration, settings persistence, 0.1.2 migration, export source selection and post-task playback. A cancellation/status race was corrected so cancelling before queued publication does not display a success message. This was a code review, not an Android UI execution.

## APK checks

- `:app:assembleDebug` and `:app:lintDebug`: passed.
- Lint: **0 errors**, 13 warnings, recorded in `verification/release-checks-0.1.3.json`.
- Package: `kr.happycall.voicelab`, version **0.1.3**, versionCode **4**.
- ARM64, minSdk 31, compile/target 36. ONNX Runtime Android stays at 1.24.3.
- Signature verified; same development certificate as 0.1.2: `059a7d71317de8a637c033d77a6af478a5df9d2d3fae32e9c82073e779cb55c5`.
- APK 16 KiB ZIP alignment passed. The native libraries are byte-identical to the preceding verified version.
- Sonic license and notice are packaged inside the APK.
- APK size: **26,394,376 bytes**.
- APK SHA-256: `8e8e22f44dbc22cb438c22aaa43c1b855c4a7aae2fc405497f485145bbbc1dc9`.
- Existing model files, voice profiles and their storage locations remain unchanged.

## Device limits and next use

No physical S26 or Android emulator was available for this update. The user's prior synthesis success is evidence for 0.1.2; it is not represented as direct 0.1.3 testing. Actual slider UI, playback/export, device latency, thermals, pronunciation and voice similarity remain handset checks.

Install over the existing app. If the prior generated WAV remains, try **가볍게 보정**, then **설정 적용해서 듣기**; compare with **보정 전 합성 원본 듣기**. Otherwise generate a short sentence first. Choose **현재 설정으로 WAV 저장** to export the adjusted result.

In future HappyCall integration, fixed opening, status, waiting and handoff phrases can be pre-generated to avoid synthesis waiting during calls. Streaming new speech would reduce first-audio latency, not automatically the total calculation time. GPU/NPU or quantized models need separate compatibility, quality and device benchmarks; they are not added here.

## Primary references

- https://github.com/waywardgeek/sonic
- https://github.com/ASLP-lab/M5-TTS
- https://huggingface.co/ASLP-lab/M5-TTS-50M-ONNX
- https://onnxruntime.ai/docs/tutorials/mobile/

Historical, unchanged checks are retained in `VERIFICATION-0.1.0.md`, `VERIFICATION-0.1.1.md` and `VERIFICATION-0.1.2.md`.
