> **Archived development evidence:** Results and environment descriptions in this document belong to the recovered source package. They were not rerun or independently confirmed during this repository import. Reproduction instructions may require dependencies and model files that are not included.

# Voice Lab 0.1.2: Android tokenizer compatibility update

## Observed report and cause

The user's Galaxy S26 Ultra screenshot shows a saved voice profile of approximately 4.8 seconds. Voice registration therefore completed on the user's phone. Starting synthesis then reports:

```text
토크나이저를 읽을 수 없습니다:
UNICODE_CHARACTER_CLASS flag not supported
```

The tokenizer constructor read the JSON before compiling its pre-tokenization regular expression with `Pattern.UNICODE_CHARACTER_CLASS`. Android explicitly rejects that flag. This code path and exception match the report; the message does not indicate a missing or corrupt model download.

Primary Android documentation: https://developer.android.com/reference/java/util/regex/Pattern

## Change and data continuity

- The tokenizer now compiles the expression without the unsupported flag.
- Explicit `IsWhite_Space` properties preserve Unicode whitespace behavior across Android ICU and desktop Java. Android supports these binary properties from Android 10; this app requires Android 12 or later.
- `UNICODE_CASE` is retained for desktop Unicode case folding. Android accepts and ignores that flag because its case-insensitive matching is already Unicode based.
- Vocabulary, merges, special tokens, the pinned model revision, model storage, reference codes, voice profile format and profile storage are unchanged.
- Package `kr.happycall.voicelab` and the development signing certificate are unchanged. Version is **0.1.2**, versionCode **3**.
- ONNX Runtime Android remains **1.24.3**. The earlier reference-length guard and local crash diagnostics remain in place.
- Existing users should install over the previous app and synthesize with their saved voice. They do not need to redownload the model or register their voice again.

## Tokenizer verification

**212 full token-sequence cases passed** against independently generated Hugging Face `tokenizers==0.21.4` results for the pinned official tokenizer. These include Korean, the exact screenshot target, the Korean-conditioned reference-plus-target input, mixed scripts, emoji, all Unicode White_Space characters, adjacent non-whitespace characters, line breaks and Unicode case folding.

The production Java pattern and its actual flags were exported and tested with **ICU4C 76**. All **212 pre-tokenization split cases** matched the independent reference. No unsupported Android flag was present. This is a host test of the same backend family Android uses, not an Android device or emulator run.

Structured evidence:

- `verification/tokenizer-fix-0.1.2.json`
- `verification/tokenizer-icu-0.1.2.json`
- `tests/TOKENIZER_ANDROID_FIX.md`
- `tests/ANDROID_REGEX_TESTS.md`

## Real native model execution

The updated tokenizer was used with the actual official encoder, text-to-speech model and cached decoder through desktop ONNX Runtime 1.24.3. The reference was the official internal 4.32-second test sample, not the user's voice recording.

The exact screenshot target was generated:

> 충전 속도가 느려 불편하셨겠습니다. 잠시만 기다려 주시면 담당자에게 연결해 드리겠습니다.

Observed output:

| Measurement | Result |
|---|---:|
| Generated frames | 73 |
| WAV duration | 5.74 seconds |
| Format | 24 kHz, mono, PCM16 |
| Samples | 137,760 |
| EOS reached | Yes |
| Length truncation | No |
| Peak / RMS | 0.4779 / 0.0553 |
| Clipped samples | 0 |
| Host first-load generation time | 14.19 seconds |

A shorter sentence also produced a valid 3.58-second WAV. Native cancellation and partial-output cleanup passed. These measurements establish execution and valid non-silent output; they do not establish pronunciation quality or similarity to the user's voice. Host execution time is not an S26 speed estimate.

## APK checks

- `:app:assembleDebug` and `:app:lintDebug`: passed; **0 errors**, 11 warnings.
- Android package and version: `kr.happycall.voicelab`, **0.1.2 / code 3**.
- ARM64 only; minSdk 31, compile/target SDK 36.
- Signature verification passed. Certificate SHA-256 matches the preceding version: `059a7d71317de8a637c033d77a6af478a5df9d2d3fae32e9c82073e779cb55c5`.
- Both packaged native libraries are byte-identical to the verified 0.1.1 runtime libraries. Their 16 KiB ELF alignment remains unchanged, and the new APK passes 16 KiB ZIP alignment checks.
- APK size: **26,356,405 bytes**.
- APK SHA-256: `6ef94666f27cbfe9cf57ded855b2c1cc79978acc57a3eec0943fdd476ccd1f98`.
- Structured artifact checks: `verification/release-checks-0.1.2.json`.

Historical unchanged utility and registration checks are in `VERIFICATION-0.1.0.md` and `VERIFICATION-0.1.1.md`; they were not all repeated for this focused fix.

## Device verification still needed

No physical S26 or Android emulator was available in the build environment. This release fixes the identified Android regex exception and passes the targeted host checks, but on-device synthesis, ARM execution, speed, heat, pronunciation and voice similarity remain to be observed on the user's phone.

Install the update without uninstalling or clearing app data. Keep **내 목소리 1** selected and press **이 목소리로 음성 생성** again with the existing sentence. If a different error appears, the visible message and retained **진단 정보 복사** output can identify the next stage.
