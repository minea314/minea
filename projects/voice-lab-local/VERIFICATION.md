> **Archived development evidence:** Results and environment descriptions in this document belong to the recovered source package. They were not rerun or independently confirmed during this repository import. Reproduction instructions may require dependencies and model files that are not included.

# Voice Lab 0.1.4: mood preset selection

## Scope and behavior

The user requested an option to change the voice's mood. This update adds named combinations of the existing local speed, pitch and ending-lift controls. Names describe a listening experiment, not validated emotion generation.

| Preset | Speed | Global pitch | Ending lift |
|---|---:|---:|---:|
| 원본 | 1.00 | 0 | 0 |
| 친절한 안내 | 1.05 | +0.5 semitones | +0.25 semitones |
| 밝게 | 1.10 | +1.0 semitones | +0.5 semitones |
| 차분하게 | 0.95 | -0.5 semitones | 0 |
| 빠른 안내 | 1.10 | 0 | 0 |
| 가볍게 보정 | 1.10 | +0.5 semitones | +0.5 semitones |

The picker updates the visible sliders. Further manual changes show the matching preset or 직접 조절. Selected values use the existing persistence mechanism; previous 0.1.3 custom settings and the original gentle preset remain valid. Apply-and-listen and WAV export use the same existing processing path. No new model inference is needed to change the mood of an already generated WAV.

The original WAV is retained, neutral settings are unchanged, and future generation uses the selected post-processing values. The package, signing certificate, downloaded models and registered voice profiles remain unchanged.

## Meaning and limitations

No mood or emotion text is inserted into the synthesis prompt. The app still uses the original empty caption/accent fields in its ONNX conditioning. These presets do not generate laughter, breathiness, semantic emphasis or newly acted sentence-level emotion.

The official project's roadmap describes explicit emotion, speaking-style and paralinguistic control as planned work. A separate PyTorch interface has caption/accent arguments; their existence is not evidence of reliable Korean emotion control in this app's pinned ONNX path. This release makes no blanket claim that all M5-TTS paths lack such inputs.

Primary reference: https://github.com/ASLP-lab/M5-TTS#limitations-and-roadmap

## Verification completed

- Independent read-only review found all six preset mappings valid and unique.
- Picker/default/custom matching uses the same float calculation as the existing sliders.
- Initialization order, busy/recording guards and single-save behavior were reviewed.
- No emotion-prompt injection was added.
- Core generation, audio processing, Sonic, tokenizer, model management and profile source files are byte-identical to 0.1.3.
- No new mapping-only unit tests were added. The unchanged audio and native-generation test results remain in `VERIFICATION-0.1.3.md`; the 52 audio checks were not rerun for this UI change.
- `:app:assembleDebug` and `:app:lintDebug` passed, with 0 errors and 15 warnings.
- Signature verification and 16 KiB APK ZIP alignment passed.
- Native libraries are byte-identical to the previous verified APK.

## Artifact

- Package: `kr.happycall.voicelab`.
- Version: **0.1.4**, versionCode **5**.
- Certificate SHA-256: `059a7d71317de8a637c033d77a6af478a5df9d2d3fae32e9c82073e779cb55c5`.
- APK size: **26,394,376 bytes**.
- APK SHA-256: `56f7e4e90a58e7860c9acb5c3d02432aed3c864af997fdf1af65cea064858ab8`.
- Structured results: `verification/release-checks-0.1.4.json`.

No physical S26 or Android emulator was executed. Preset UI, perceived mood and naturalness on the user's recording remain handset observations; the previous user's synthesis success does not establish this update's direct device testing.

## Use

Install over the existing app. In 목소리 분위기 · 음성 보정, press 분위기 선택, choose a preset, then press 설정 적용해서 듣기. Compare with 보정 전 합성 원본 듣기 and optionally save with 현재 설정으로 WAV 저장. Start with 친절한 안내 or 차분하게 for the HappyCall experiment. These are suggested comparison settings, not a guaranteed perceptual result.
