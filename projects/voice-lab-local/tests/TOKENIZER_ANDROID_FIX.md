> **Archived development evidence:** Results and environment descriptions in this document belong to the recovered source package. They were not rerun or independently confirmed during this repository import. Reproduction instructions may require dependencies and model files that are not included.

# Android tokenizer compatibility regression (0.1.2)

The user's screenshot showed a successfully registered 4.8-second reference and the error `UNICODE_CHARACTER_CLASS flag not supported` when creating new speech. The prior tokenizer passed `Pattern.UNICODE_CHARACTER_CLASS` to Android's `Pattern.compile`. Android explicitly rejects that flag because its character classes are already Unicode-aware.

## Production fix

`BpeTokenizer.compilePieces(String)` rewrites the two whitespace shorthands used by the pinned tokenizer (`\s` and `\S`) into explicit `\p{IsWhite_Space}` and `\P{IsWhite_Space}` properties, and compiles with supported `Pattern.UNICODE_CASE` only. The property prefix is supported on Android 10+, while this app's minimum is Android 12/API 31. Android accepts and ignores `UNICODE_CASE` because case-insensitive matching is already Unicode-aware; on desktop Java it preserves the original Unicode folding behavior.

This avoids platform detection and avoids silently changing Unicode whitespace into desktop Java's ASCII-only shorthand behavior. No vocabulary, merge rule, special token, model download or voice-profile format changes.

Official Android reference:
https://developer.android.com/reference/java/util/regex/Pattern

## Independent expected token IDs

Regenerate with:

```sh
python tests/generate_tokenizer_fixtures.py path/to/tokenizer.json tests/tokenizer-parity-fixtures.json
```

The expected IDs come from Hugging Face `tokenizers==0.21.4`. The production Java tokenizer passed all **212** complete token sequences. These include the previous 114 cases, every Unicode White_Space character, nearby non-whitespace characters, leading/trailing/newline contexts, Unicode case folding (including long s), mixed scripts, emoji, and the user's exact reference/target sentence with actual Korean conditioning.

The production pattern export also rejects the unsupported flag if it reappears. `TokenizerPatternExport.java` and `android_regex_icu_check.py` exercise the exported production expression with host ICU4C. That check passed all 212 raw-split cases against independent Hugging Face Split output, using native flags zero. Android's regex engine is based on ICU; this check is a backend surrogate, **not an Android device or emulator run**. See `verification/tokenizer-icu-0.1.2.json`.

## Actual model pipeline

Using the updated production tokenizer and desktop ONNX Runtime 1.24.3, the actual 4.32-second internal reference encoded to 54 frames, the Korean target generated 46 frames with EOS reached, and the decoder wrote a complete 3.58-second mono 24 kHz PCM16 WAV. A second native generation cancelled and removed its partial output. Test timing is from Linux x86_64 and is not an S26 estimate.

A second single run used the screenshot's exact longer target: `충전 속도가 느려 불편하셨겠습니다. 잠시만 기다려 주시면 담당자에게 연결해 드리겠습니다.` It produced **73 frames / 5.74 seconds**, reached EOS without truncation, and wrote valid 24 kHz mono PCM16 samples. This run used the official internal reference, not the user's unavailable recording. `EngineHostSmoke` now accepts optional fifth argument target text for reproducing this focused case.

Structured evidence: `verification/tokenizer-fix-0.1.2.json`.
The reference sample, derived voice data and generated WAV remain internal test fixtures and are not shipped as the user's voice.

## Device limit

No physical S26 was available. The screenshot supplies direct evidence for the unsupported Android flag failure, official documentation defines the supported replacement semantics, and the independent token-ID/ICU checks guard meaning preservation. The updated APK still requires the user's phone to verify the complete Android generation path.
