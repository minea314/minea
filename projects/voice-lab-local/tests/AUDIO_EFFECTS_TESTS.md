> **Archived development evidence:** Results and environment descriptions in this document belong to the recovered source package. They were not rerun or independently confirmed during this repository import. Reproduction instructions may require dependencies and model files that are not included.

# Voice Lab 0.1.3 audio controls

## Implementation and scope

`VoiceAudioEffects` performs local post-processing on the app's original 24 kHz,
mono, PCM16 generated WAV. It never runs the neural model or changes the saved
reference voice. It produces a completed WAV that can be used identically by
playback and export; the player should remain at its default speed and pitch.
Every adjustment must start from the original generated WAV, not an earlier
adjusted result.

The wrapper supports:

- Speed: 0.80–1.30, independently from constant pitch.
- Constant pitch: -3–+3 semitones, using the frequency ratio `2^(semitones/12)`.
- Experimental end lift: 0–1.5 additional semitones, default 0. A smoothstep ramp
  runs over the final 35% of the original audio timeline, updated in 20 ms chunks.
  It does not identify sentence ends, voiced segments or the cause of a drooping
  voice. This setting uses Sonic's vocal-chord pitch path because its ordinary
  fixed-rate resampler keeps phase counters for a constant rate. A small duration
  change and timbre changes are possible; it is not guaranteed natural prosody.

Neutral settings return the original file byte-exactly without a new output.
The wrapper accepts only the canonical WAV layout produced by `WavSink`, with a
maximum original length of 40 seconds. At 0.80 speed, an output can be around
50 seconds, so a separate 51-second output bound is used. The wrapper streams
small chunks through Sonic and checks cancellation between input/output chunks.
An adjusted file is committed with an atomic move only after the writer closes
successfully. Cancellation removes the temporary file and preserves the original
and any previous destination.

## Dependency provenance

Primary upstream: https://github.com/waywardgeek/sonic

Pinned revision: `b93885dcb70aae50c6f76b0fe4e0868f029a077e`

The upstream `Sonic.java` is vendored under
`kr.happycall.voicelab.audio`; only its package name and a modification comment
were changed. The DSP is otherwise unchanged. The full Apache-2.0 license and
copyright/source notice are included in the APK's `assets/licenses/` directory.
No native library, Android dependency or network operation was added.

Upstream source SHA-256:
`c23fb313fafa9cdab4c9aa291bfdc2426f33a42d0e19e3e8d1cfd3f85258d7df`

## Targeted checks and observed results

`VoiceAudioEffectsChecks` passed **52 checks** using the real DSP. These include
independent duration and measured waveform frequency checks, original-file
preservation, format/data lengths, the 40-second input/50-second output case,
pre-cancellation and cancellation during processing, partial-file cleanup,
malformed WAV and size bounds, and invalid/NaN settings.

For a 4-second harmonic 180 Hz input:

| Setting | Output duration | Measured fundamental |
|---|---:|---:|
| Speed 0.80, pitch 0 | 5.0042 s | 180.09 Hz |
| Speed 1.30, pitch 0 | 3.0734 s | 179.87 Hz |
| Speed 1.00, pitch +3 | 4.0005 s | 214.16 Hz |
| Speed 1.00, pitch -3 | 3.9945 s | 151.30 Hz |
| Speed 1.20, pitch +1.5 | 3.3316 s | 196.24 Hz |

The experimental +1.5 end-lift fixture measured 180.00 Hz near the beginning and
195.60 Hz near the end. Its duration was 3.9393 seconds, about 61 ms shorter than
the original. Its largest adjacent-sample change was 0.02161 on the bounded
harmonic fixture. This checks that this synthetic test did not produce a large
sample discontinuity; it does not certify perceptual quality on all speech.

The 40-second maximum fixture at speed 0.80, pitch -3, end lift +1.5 produced
49.9093 seconds of valid WAV. This was an internal boundary fixture, not speech.

An actual M5-TTS output of the user's prior screenshot text was also processed
at speed 1.10, pitch +0.5, end lift +0.5. It produced a 5.1914-second non-silent
WAV, RMS 0.05099, peak 0.42233, with zero clipped samples. The source voice was an
official internal test reference, not the user's recording. Its source bytes
were unchanged. One host run took about 19 ms for this adjustment, but this is
not a Galaxy S26 speed claim.

Full results: `verification/audio-effects-0.1.3.json`.

## Reproduce

With JDK 17 or later, run from the source project. Use an empty scratch directory
for `build/effects-fixtures`; do not supply a directory containing personal files.

```sh
mkdir -p build/effects-checks
javac -d build/effects-checks \
  app/src/main/java/kr/happycall/voicelab/WavSink.java \
  app/src/main/java/kr/happycall/voicelab/VoiceAudioEffects.java \
  app/src/main/java/kr/happycall/voicelab/audio/Sonic.java \
  tests/VoiceAudioEffectsChecks.java
java -cp build/effects-checks kr.happycall.voicelab.VoiceAudioEffectsChecks \
  build/effects-fixtures /absolute/path/to/internal-model-output.wav
```

The second argument is optional; without the real speech fixture, 48 checks run.
This suite does not execute Android UI, MediaPlayer, a physical phone or an
emulator. Voice similarity, consonant clarity and perceived ending quality need
an actual listening comparison on the user's phone.
