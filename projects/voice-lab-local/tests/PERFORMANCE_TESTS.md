> **Archived development evidence:** Results and environment descriptions in this document belong to the recovered source package. They were not rerun or independently confirmed during this repository import. Reproduction instructions may require dependencies and model files that are not included.

# Voice generation stage timing and reference decode cache (0.1.3)

## Scope

The app already retained its tokenizer, memory-mapped embeddings and three ONNX synthesis sessions between ordinary foreground requests. This update does not present existing model/session reuse as a new optimization.

`VoiceEngine.Result` now separates:

- `modelLoadSeconds`: tokenizer/embedding/session preparation inside `generate`;
- `textToCodesSeconds`: tokenization, prompt embeddings and autoregressive acoustic-code generation;
- `decodeSeconds`: reference preparation/cache lookup, cached-codec execution and WAV writing;
- `reusedSynthesis`: whether those sessions existed at request start;
- `referenceFramesReused` / `reusedReferenceDecode`: previously decoded reference frames skipped this time;
- `referenceCacheBytes`: retained ONNX output tensor payload, excluding runtime allocator/session overhead and the small copied code key.

The three stage times sum to `elapsedSeconds`. `VoiceEngine` constructor metadata validation, caller overhead and optional audio post-processing are outside these fields; the UI may measure an outer wall time separately.

## New optimization

One voice's decoder state is retained after the complete 16-frame reference chunks. A 54-frame reference caches the state after frame 48; its final six frames are still decoded in the original mixed reference/generated chunk. Full context, chunk boundaries, offsets, sampling seed and model math are preserved.

The cache key is a deep copy of the complete reference code array. A different voice replaces the single retained entry, including when its length is identical. A reference shorter than 16 frames is not cached. New voice registration, synthesis-session release, engine closure and generation exceptions release the cached result. The result owns its tensors until eviction; generation borrows them and closes only newly produced results. All operations other than `cancelCurrent()` remain on the serial worker.

`releaseReferenceDecodeCache()` is also available to the serial worker for explicit memory reclamation. It keeps the model sessions loaded, so its next generation represents the previous app's already-warm behavior without reference-prefix reuse.

## Actual host regression

`EnginePerformanceChecks.java` uses the official pinned ONNX models with desktop ONNX Runtime 1.24.3 and four CPU threads. It uses the official internal 4.32-second reference, not the user's recording.

The target is the exact screenshot sentence:

> 충전 속도가 느려 불편하셨겠습니다. 잠시만 기다려 주시면 담당자에게 연결해 드리겠습니다.

One observed run on the Linux build host:

| Mode | Model preparation | Text to codes | Codec/WAV | Total |
|---|---:|---:|---:|---:|
| Cold sessions, first reference | 6.631 s | 5.141 s | 6.139 s | 17.911 s |
| Already-warm sessions, no reference cache | <0.001 s | 4.612 s | 4.976 s | 9.588 s |
| Already-warm sessions, reused reference | <0.001 s | 4.984 s | 3.394 s | 8.378 s |

The new cache skipped 48 reference frames and retained 3,834,496 bytes of tensor payload (approximately 3.66 MiB) in this fixture. All three modes produced the same 73 generated frames and 5.74-second WAV. The WAV SHA-256 is `ab7b0c81824d6a7d47481a883c27a091235e7563522f9665dcffbdcbfc2e687f`, also identical to the previous 0.1.2 test output.

These are single host observations, not stable benchmark averages or S26 latency estimates. Model load time, CPU scheduling, thermal conditions and device implementation may differ. The comparison of already-warm runs isolates the new optimization more meaningfully than cold-versus-warm timing.

Additional real-codec checks passed:

- Reference lengths 15, 16, 17, 32, 35 and 54 frames: cached/uncached WAV bytes identical, including full and partial final reference chunks.
- Each length with a changed code but the same array dimensions: old cache invalidated, then the new voice's cached/uncached bytes identical.
- Native generation cancellation: unfinished WAV removed; a new call with a fresh cancellation token generated exactly the original output, with sessions still warm and reference cache rebuilt.
- Stage times are nonnegative and sum to the total.

The decoder boundary test uses valid synthetic code selections solely to exercise state handling; it does not claim voice/transcript alignment or assess perceptual quality.

## Reproduction

Compile production `BpeTokenizer`, `NpyEmbeddings`, `WavSink` and `VoiceEngine`, plus `tests/EnginePerformanceChecks.java`, with JDK 17+ and the desktop `onnxruntime-1.24.3.jar` and `org.json` JAR.

```sh
java -Xmx1400m -cp "CLASSES:ONNXRUNTIME_JAR:JSON_JAR" \
  kr.happycall.voicelab.EnginePerformanceChecks \
  MODEL_DIRECTORY REFERENCE_CODES_JSON EXACT_TRANSCRIPT_FILE OUTPUT_DIRECTORY
```

Reference codes may be produced by the existing `EngineHostSmoke` test. Generated audio and reference data remain internal fixtures; the distributed source contains only the test code and structured verification report.

## Remaining performance work

Ordinary integration into the HappyCall app does not itself speed up this CPU model. Fixed opening, waiting and handoff sentences can be generated ahead of time and replayed. For new dynamic text, earlier playback would require incremental code generation/decoding and a streaming audio path; this changes perceived start delay rather than automatically reducing total computation. Model quantization or another execution provider requires separate model/device compatibility and speech-quality measurement. No such changes are included in this update.

No Android phone or emulator was executed for this test. Structured evidence: `verification/performance-0.1.3.json`.
