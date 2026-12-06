> **Archived development evidence:** Results and environment descriptions in this document belong to the recovered source package. They were not rerun or independently confirmed during this repository import. Reproduction instructions may require dependencies and model files that are not included.

# Android regex compatibility regression (0.1.2)

## Confirmed platform contract

Android's official `java.util.regex.Pattern` reference states:

- `UNICODE_CHARACTER_CLASS` is unsupported; Unicode character classes are already used.
- Case-insensitive matching is Unicode-aware.
- `UNICODE_CASE` is accepted but ignored by Android.
- Regex has used ICU4C since Android 2.3; the `Is` prefix for binary properties such as `IsWhite_Space` is supported since Android 10. The app minimum is Android 12 (API31).

Primary reference: https://developer.android.com/reference/java/util/regex/Pattern

The user's screenshot provides an actual Android observation of the rejected flag. A desktop JDK alone would not catch that bug because it supports the flag.

## What ran here

There is no phone, emulator, emulator system image, adb, QEMU or KVM device in this development workspace. We did **not** claim an Android instrumentation test.

Instead, `TokenizerPatternExport.java` calls the actual production `BpeTokenizer.compilePieces` function and exports its compiled pattern and flags. It rejects the Android-unsupported bit256. The independent Python test `android_regex_icu_check.py` compiles that exact exported expression using the installed **native ICU4C76** regex library, with native flags0 (Android ignores Java's accepted Unicode-case flag64).

For all **212 cases**, both the original model expression and the production portable expression produced exactly the same string pieces as Hugging Face's Rust-backed `Split(Regex(...), behavior="isolated")` using the original model regex. The cases include the user's Korean reference and target sentence, every Unicode White_Space character, neighboring non-whitespace controls, Unicode case folding, mixed scripts, emoji and newlines.

This validates the expression syntax and split semantics against the same regex backend family Android uses. It is a **host ICU surrogate**, not the exact installed ICU version or Java wrapper on the phone. Full token-ID equivalence is separately checked by `TokenizerParity.java`.

The machine-readable result is `verification/tokenizer-icu-0.1.2.json`.

## Reproduce

Requirements: JDK17+, desktop `org.json` JAR, system `libicui18n`, Python `tokenizers==0.21.4`. No ICU headers or C compiler are required.

From the project root, set paths to your verified model and JSON dependency:

```sh
export VOICELAB_TOKENIZER="/absolute/path/to/tokenizer.json"
export VOICELAB_JSON_JAR="/absolute/path/to/json-20250517.jar"
mkdir -p build/icu-regression
javac --release 17 -encoding UTF-8 -cp "$VOICELAB_JSON_JAR" \
  -d build/icu-regression \
  app/src/main/java/kr/happycall/voicelab/BpeTokenizer.java \
  tests/TokenizerPatternExport.java
java -cp "build/icu-regression:$VOICELAB_JSON_JAR" \
  kr.happycall.voicelab.TokenizerPatternExport \
  "$VOICELAB_TOKENIZER" build/icu-regression/production-pattern.json
python tests/android_regex_icu_check.py \
  "$VOICELAB_TOKENIZER" build/icu-regression/production-pattern.json \
  tests/tokenizer-parity-fixtures.json build/icu-regression/result.json
```

The expected report has `cases:212`, `production_java_flags:64`, both matching fields `true`, and `android_device_executed:false`.
