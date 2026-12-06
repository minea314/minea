> **Archived development evidence:** Results and environment descriptions in this document belong to the recovered source package. They were not rerun or independently confirmed during this repository import. Reproduction instructions may require dependencies and model files that are not included.

# Native inference verification

These host tests exercise the same Java inference classes used by the APK. They do not require Android framework classes. The desktop Java ONNX Runtime 1.24.3 artifact supplies the Linux native runtime; the APK uses the matching Android artifact.

`TokenizerParity.java` compares 114 complete token sequences with independent Hugging Face `tokenizers==0.21.4` output. The fixtures include Korean, actual Korean conditioning, numbers, English, multilingual text, emoji, added tokens, and varied whitespace. `generate_tokenizer_fixtures.py` regenerates the fixtures from the pinned official `tokenizer.json`.

`EngineHostSmoke.java` expects four arguments:

1. Verified directory of the ten pinned model files.
2. A mono 24 kHz float32 little-endian reference PCM file, one to six seconds long.
3. A UTF-8 file containing the exact words in the reference recording.
4. Destination WAV path.

It runs the real reference encoder, generates a short Korean sentence through the backbone, acoustic generator, and cached codec, verifies completion, and cancels a second native generation. It checks that cancellation removes unfinished WAV output. The test writes a result JSON and reference-code JSON beside the WAV, solely in the test output directory. Do not distribute someone else's reference recording as the user's voice.

Compile the production `BpeTokenizer`, `NpyEmbeddings`, `VoiceEngine`, and `WavSink` classes together with the two test classes using JDK 17+ and `onnxruntime-1.24.3.jar` plus a desktop `org.json` JAR. Run `kr.happycall.voicelab.TokenizerParity` with the tokenizer path and fixture path, then run `kr.happycall.voicelab.EngineHostSmoke` with the arguments above.

## Historical 0.1.0 verification

For updated 0.1.1 runtime validation and the six-second registration cap, see `ENCODER_REGISTRATION_CHECKS.md` and `verification/encoder-registration-0.1.1.json`. The results below were recorded for the previous build.

The 114 tokenizer cases passed. The native smoke used the upstream demonstration recording only as an internal test reference; no voice profile or demonstration recording is shipped in the APK.

The encoder produced 54 reference frames from 4.32 seconds of input. The requested Korean sentence produced 46 acoustic frames and a 3.58-second, mono 24 kHz PCM16 WAV, with EOS reached rather than the frame limit. WAV peak was 0.6223, RMS was 0.0874, and there were no clipped samples. A second generation stopped within 6 ms after cancellation in this host run and left no partial output. Timings vary by machine and must not be presented as Samsung S26 Ultra measurements.

This validates the native tensor pipeline, tokenizer agreement, output structure, and cancellation. It does not establish voice similarity, Korean pronunciation quality, or performance on an actual handset. Those require testing with the user's own recording on their phone.
