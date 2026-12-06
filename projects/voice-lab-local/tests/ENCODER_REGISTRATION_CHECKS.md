> **Archived development evidence:** Results and environment descriptions in this document belong to the recovered source package. They were not rerun or independently confirmed during this repository import. Reproduction instructions may require dependencies and model files that are not included.

# Registration stability checks (0.1.1)

The native reference encoder previously accepted a whole recording up to 30 seconds.
It has no streaming cache inputs in this published ONNX graph. Arbitrarily encoding
separate chunks or silently shortening the audio while keeping the full transcript
would change the reference condition. Version 0.1.1 therefore accepts a complete
1–6 second recording and asks the user to record a shorter complete sentence when
it is too long. Previously stored profiles retain their original format.

`RegistrationLengthChecks.java` exercises the pure preflight bounds. Nine checks
pass, including exactly one second, exactly six seconds, one sample over the
limit, a 20-second input, and integer extremes. The test never constructs a native
engine. The app can call `VoiceEngine.validateRegistrationLength(sampleCount)`
before creating an engine.

`EncoderMemoryProbe.java` is a host-only, isolated-process measurement of the exact
public encoder. It prints RSS around session creation and execution, validates all
output code values, and hashes the codes. Arguments are:

1. `codec_encoder.onnx` path.
2. Mono 24 kHz float32 little-endian reference audio path.
3. Duration in seconds (reference data is repeated only as a measurement fixture).
4. Optional `baseline` or `compact` session configuration.

The baseline mirrors the application’s four CPU threads and graph optimization.
The experimental compact configuration uses one CPU thread, BASIC optimization,
no prepacking, and no memory-pattern optimization. It was measured, not adopted:
it did not materially reduce peak memory for the short reference.

## Original runtime host measurements

On Linux x86_64 using ONNX Runtime 1.23.2, a fresh JVM process was sampled every
20 ms and stopped if RSS exceeded 2,000,000 KiB or elapsed time exceeded 90 seconds.
All these runs completed without reaching the stop limit:

| Input length | Session configuration | Observed peak process RSS (KiB) |
|---|---|---:|
| 4.32 seconds | Baseline | 571,248 |
| 10 seconds | Baseline | 902,632 |
| 20 seconds | Baseline | 1,429,568 |
| 4.32 seconds | Compact experiment | 585,636 |
| 6 seconds | Compact experiment | 663,808 |

The 4.32-second output code digest was identical for baseline and compact settings.
The observed transient allocation increases substantially with recording length.
These are sampled process RSS values on the host, not exact allocation bounds or
Samsung handset measurements. They establish why avoiding long references is a
useful safeguard; they do not prove the cause of the user's process exit.

The production runtime update and real pipeline verification are recorded in the
release verification document. The latest Android native binary still needs a
physical-phone test because host x86_64 inference does not exercise ARM CPU dispatch.

## Updated runtime verification

With the official desktop ONNX Runtime **1.24.3** artifact, the actual six-second
encoder run produced 75 valid frames with an observed peak process RSS of
776,444 KiB. The 4.32-second complete reference also passed the full encoder,
Korean-conditioned generation and cached WAV decoding pipeline. Its reference
codes exactly matched the previous runtime's codes for the same input.

The generated WAV was 3.58 seconds (46 frames; EOS reached), 24 kHz mono PCM16.
Native cancellation of a second generation stopped in 2 ms in that host run and
removed its partial output. The full pipeline process peaked at 1,582,420 KiB,
which includes retained synthesis models rather than registration alone.
All nine preflight boundary checks passed against the updated classes.

Machine-readable observations are in
`verification/encoder-registration-0.1.1.json`. These checks do not reproduce or
rule out an ARM-specific illegal-instruction crash; the actual phone remains
the required verification for the updated Android runtime.
