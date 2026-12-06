> **Archived development evidence:** Results and environment descriptions in this document belong to the recovered source package. They were not rerun or independently confirmed during this repository import. Reproduction instructions may require dependencies and model files that are not included.

# Audio import and profile checks

`AudioUtilitiesSmoke.java` exercises the production `AudioFiles`, `WavSink`, and `VoiceProfiles` classes on a desktop JVM. It synthesizes simple test tones; it contains no person's voice and does not need a trained voice model.

## Requirements

- JDK 17 or newer.
- Android SDK platform 36 `android.jar` for compiling the Android method signatures.
- Desktop `org.json:json:20250517` JAR for running the profile JSON operations. The app itself uses Android's built-in `org.json`.

Run the following from the project root. Set the two paths to the actual JAR locations on the development machine:

```sh
export VOICELAB_ANDROID_JAR="/absolute/path/to/android-sdk/platforms/android-36/android.jar"
export VOICELAB_JSON_JAR="/absolute/path/to/json-20250517.jar"
mkdir -p build/audio-host-tests
javac --release 17 -encoding UTF-8 \
  -cp "$VOICELAB_ANDROID_JAR" \
  -d build/audio-host-tests \
  app/src/main/java/kr/happycall/voicelab/AudioFiles.java \
  app/src/main/java/kr/happycall/voicelab/WavSink.java \
  app/src/main/java/kr/happycall/voicelab/LocalRecorder.java \
  app/src/main/java/kr/happycall/voicelab/VoiceProfiles.java \
  tests/AudioUtilitiesSmoke.java
java -cp "build/audio-host-tests:$VOICELAB_JSON_JAR:$VOICELAB_ANDROID_JAR" AudioUtilitiesSmoke
```

Keep the desktop JSON JAR before `android.jar` on the runtime class path: Android's framework JAR contains method stubs rather than an executable desktop JSON implementation. On Windows, use `;` rather than `:` between class-path entries.

The expected result is `PASS 20 audio/profile boundary checks`. The test prints the temporary directory containing its generated fixtures.

The low-level audio utility still accepts up to 30 seconds so existing files can be read. The 0.1.1 Activity and encoder independently restrict **new registration** to six seconds before native inference.

## What the checks establish

- Streaming PCM16 WAV has correct RIFF/data sizes, mono channel count, sample rate, duration, and bounded quantization error.
- Stereo 48 kHz WAV is mixed and resampled to the expected number of 24 kHz mono samples.
- The resampler preserves a tone in the speech band and suppresses an 18 kHz tone that would otherwise alias after 48-to-24 kHz conversion.
- Import rejects audio longer than 30 seconds without truncating it, rejects an incomplete WAV, and observes cancellation.
- Profiles preserve an exact Korean transcript including negation and all 375 × 16 acoustic codes.
- Profiles reject excessive frame counts and codes outside 0–2047, isolate saved data from later mutations of the caller's array, exclude a mismatched encoder identity, and support deletion.

## Device checks still required

These host checks do not execute `AudioRecord`, `MediaExtractor`, `MediaCodec`, or `MediaPlayer`. On the target phone, confirm microphone permission and recording start/stop, 6-second auto-stop, cancellation when leaving the app, M4A import from Samsung Voice Recorder, WAV playback, and export through Android's file picker. Signal-level checks do not measure naturalness or speaker similarity.
