package kr.happycall.voicelab;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OnnxValue;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.LongBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Original Java client for the published M5 FP32 ONNX tensor contracts.
 * All methods except cancelCurrent() belong to one serial worker. This class never uses a network.
 */
public final class VoiceEngine implements AutoCloseable {
    public interface Progress { void update(String message); }
    public static final int SAMPLE_RATE = 24000;
    /** A whole, accurately transcribed reference; never silently cropped or independently chunked. */
    public static final int MAX_REFERENCE_SECONDS = 6;
    public static final int MAX_TEXT_CHARACTERS = 200;
    private static final int WIDTH = 512, BOOKS = 16, AUDIO_VOCAB = 2051, HOP = 1920;
    private static final int MAX_FRAMES = 500, DECODE_CHUNK = 16;
    private static final String ENCODER_HASH = "ae0364957dd52df283e88baea8ea09d1f1f34b579cd53d2806b38290ebc03b57";
    private static final long ENCODER_BYTES = 190632314L;

    public static final class Result {
        public final double elapsedSeconds, audioSeconds;
        public final double modelLoadSeconds, textToCodesSeconds, decodeSeconds;
        public final int frames, segments;
        public final int referenceFramesReused;
        public final boolean truncated, reusedSynthesis, reusedReferenceDecode;
        /** Tensor payload only; excludes ONNX Runtime allocator/session overhead. */
        public final long referenceCacheBytes;
        public final long seed;
        public final String provider = "onnxruntime_cpu_local";
        Result(double elapsed, double audio, int frames, boolean truncated, long seed,
               double modelLoad, double textToCodes, double decode, boolean reusedSynthesis,
               int referenceFramesReused, long referenceCacheBytes) {
            this.elapsedSeconds = elapsed; this.audioSeconds = audio; this.frames = frames;
            this.segments = 1; this.truncated = truncated; this.seed = seed;
            this.modelLoadSeconds = modelLoad; this.textToCodesSeconds = textToCodes;
            this.decodeSeconds = decode; this.reusedSynthesis = reusedSynthesis;
            this.referenceFramesReused = referenceFramesReused;
            this.reusedReferenceDecode = referenceFramesReused > 0;
            this.referenceCacheBytes = referenceCacheBytes;
        }
    }

    private final File root;
    private final int threads;
    private final JSONObject model, decoderMetadata;
    private final OrtEnvironment environment = OrtEnvironment.getEnvironment();
    private final Object cancellationLock = new Object();
    private OrtSession.RunOptions activeRun;
    private OrtSession languageModel, audioModel, decoder;
    private NpyEmbeddings textVectors, audioVectors;
    private BpeTokenizer tokenizer;
    /** One immutable reference prefix, ending at the original 16-frame decode boundary. */
    private OrtSession.Result decoderReferenceState;
    private long[][] decoderReferenceCodes;
    private int decoderReferenceFrames;
    private long decoderReferenceBytes;
    private boolean closed;

    public VoiceEngine(File modelRoot, int threads, Progress progress) throws Exception {
        if (threads < 1 || threads > 8) throw new IllegalArgumentException("CPU 스레드는 1~8개로 설정해 주세요.");
        environment.setTelemetry(false);
        this.root = modelRoot; this.threads = threads;
        model = readJson(new File(root, "manifest.json"));
        decoderMetadata = readJson(new File(root, "codec_cached.json"));
        require("m5-llama-rq16-qwen3-12hz".equals(model.getString("architecture")), "지원하지 않는 모델 구조입니다.");
        requireNumbers(model, new String[]{"format_version", "layers", "kv_heads", "head_dim", "hidden_size", "codebooks", "audio_vocab", "sample_rate", "hop_length", "topk", "min_frames", "max_sequence"}, new int[]{1, 8, 2, 64, WIDTH, BOOKS, AUDIO_VOCAB, SAMPLE_RATE, HOP, 10, 6, 2048});
        require(Math.abs(model.getDouble("temperature") - 0.9) < 0.000001, "모델 샘플링 설정이 다릅니다.");
        requireNumbers(decoderMetadata, new String[]{"format_version", "layers", "kv_heads", "head_dim", "window"}, new int[]{1, 8, 16, 64, 72});
        require(ENCODER_HASH.equals(readJson(new File(root, "codec_identity.json")).getString("encoder_sha256")), "참조 음성 인코더와 모델의 버전이 다릅니다. 모델을 다시 받아 주세요.");
        JSONArray states = decoderMetadata.getJSONArray("states"), inputs = decoderMetadata.getJSONArray("inputs"), outputs = decoderMetadata.getJSONArray("outputs");
        require(states.length() == 21 && inputs.length() == 24 && outputs.length() == 23, "음성 디코더 상태 구성이 다릅니다.");
        require("codes".equals(inputs.getString(0)) && "offset".equals(inputs.getString(1)) && "past".equals(inputs.getString(2)) && "audio".equals(outputs.getString(0)) && "present".equals(outputs.getString(1)), "음성 디코더 입출력 구성이 다릅니다.");
        for (int i = 0; i < states.length(); i++) require(("conv_" + i).equals(inputs.getString(i + 3)) && ("next_conv_" + i).equals(outputs.getString(i + 2)), "음성 디코더 상태 이름이 다릅니다.");
        update(progress, "로컬 모델 파일 확인 완료");
    }

    /** Cancel the active native graph as well as the Java loop. Safe to call from the UI thread. */
    public void cancelCurrent() {
        synchronized (cancellationLock) {
            if (activeRun != null) try { activeRun.setTerminate(true); } catch (OrtException ignored) { }
        }
    }

    /** Encode reference audio once; returned rows are 12.5 Hz acoustic frames with 16 codebooks. */
    public long[][] registerVoice(float[] pcm24k, AtomicBoolean cancelled, Progress progress) throws Exception {
        ensureOpen(); check(cancelled);
        require(pcm24k != null, "분석할 녹음이 없습니다.");
        validateRegistrationLength(pcm24k.length);
        float peak = 0;
        for (float sample : pcm24k) {
            require(Float.isFinite(sample), "녹음에 잘못된 오디오 값이 있습니다.");
            peak = Math.max(peak, Math.abs(sample));
        }
        require(peak > 0.001f, "녹음 소리가 너무 작거나 비어 있습니다.");
        update(progress, String.format(java.util.Locale.KOREA,
                "목소리 분석 준비 · %.2f초 녹음", pcm24k.length / (double) SAMPLE_RATE));
        releaseSynthesis();
        File encoderFile = new File(root, "codec_encoder.onnx");
        update(progress, "참조 음성 모델 무결성 확인 중…");
        verifyEncoder(encoderFile, cancelled);
        OrtSession.RunOptions options = beginRun();
        try (OrtSession.SessionOptions sessionOptions = sessionOptions()) {
            check(cancelled);
            update(progress, "내 목소리 분석 모델을 여는 중…");
            try (OrtSession encoder = environment.createSession(encoderFile.getAbsolutePath(), sessionOptions)) {
                check(cancelled);
                update(progress, "분석 모델 준비 완료 · 녹음 입력을 준비하는 중…");
                FloatBuffer samples = floats(pcm24k.length); samples.put(pcm24k).rewind();
                try (OnnxTensor input = OnnxTensor.createTensor(environment, samples, new long[]{1, pcm24k.length})) {
                    update(progress, String.format(java.util.Locale.KOREA,
                            "목소리 특징 추출 중 · %.2f초 녹음", pcm24k.length / (double) SAMPLE_RATE));
                    try (OrtSession.Result result = encoder.run(Collections.singletonMap("audio", input), options)) {
                        check(cancelled);
                        update(progress, "목소리 특징 추출 완료 · 분석 결과를 확인하는 중…");
                        OnnxTensor encoded = (OnnxTensor) result.get(0);
                        long[] shape = encoded.getInfo().getShape();
                        int count = (pcm24k.length + HOP - 1) / HOP;
                        require(shape.length == 3 && shape[0] == 1 && shape[1] == BOOKS && shape[2] >= count && shape[2] <= 1000, "참조 음성 분석 결과가 모델 형식과 다릅니다.");
                        LongBuffer source = encoded.getLongBuffer();
                        long[][] codes = new long[count][BOOKS];
                        for (int frame = 0; frame < count; frame++) for (int book = 0; book < BOOKS; book++) {
                            long code = source.get(Math.toIntExact(book * shape[2] + frame));
                            require(code >= 0 && code < 2048, "참조 음성 분석 결과가 유효하지 않습니다.");
                            codes[frame][book] = code;
                        }
                        update(progress, "목소리 등록 완료 · 서버로 전송하지 않았습니다");
                        return codes;
                    }
                }
            }
        } catch (Exception e) {
            if (cancelled.get()) throw new InterruptedIOException("목소리 등록을 취소했습니다.");
            throw e;
        } finally { finishRun(options); }
    }

    /** Call before model loading. Keeping all samples preserves reference/transcript alignment. */
    public static void validateRegistrationLength(int sampleCount) throws IOException {
        require(sampleCount >= SAMPLE_RATE,
                "참조 음성은 1초 이상이어야 합니다. 짧은 문장 전체를 3~5초 정도로 녹음해 주세요.");
        require(sampleCount <= SAMPLE_RATE * MAX_REFERENCE_SECONDS,
                "분석 메모리를 줄이기 위해 등록할 녹음은 6초 이하로 제한합니다. 문장 전체를 짧게 다시 녹음하고 대본도 맞춰 주세요. 기존 녹음을 자동으로 자르지는 않습니다.");
    }

    public Result generate(String text, String referenceText, long[][] codes, File wav,
                           AtomicBoolean cancelled, Progress progress) throws Exception {
        return generate(text, referenceText, codes, wav, cancelled, progress, 1234L);
    }

    public Result generate(String text, String referenceText, long[][] codes, File wav,
                           AtomicBoolean cancelled, Progress progress, long seed) throws Exception {
        ensureOpen(); check(cancelled);
        require(text != null && !text.trim().isEmpty(), "읽을 문장을 입력해 주세요.");
        require(text.codePointCount(0, text.length()) <= MAX_TEXT_CHARACTERS, "테스트 문장은 200자 이내로 입력해 주세요.");
        require(referenceText != null && !referenceText.trim().isEmpty(), "녹음한 내용과 정확히 같은 대본이 필요합니다.");
        validateReference(codes);
        String prompt = conditioned(referenceText, text);
        long started = System.nanoTime();
        OrtSession.RunOptions options = beginRun();
        boolean success = false;
        try {
            boolean reusedSynthesis = languageModel != null && audioModel != null && decoder != null;
            loadSynthesis(cancelled, progress);
            long loaded = System.nanoTime();
            long[] textIds = tokenizer.encode(prompt);
            int prefixLength = textIds.length + codes.length;
            require(prefixLength + MAX_FRAMES <= model.getInt("max_sequence"), "녹음 대본이나 문장이 너무 깁니다. 짧게 줄여 주세요.");
            Generation generated = acousticFrames(textIds, codes, prefixLength, cancelled, progress, options, seed);
            long codesFinished = System.nanoTime();
            require(!generated.frames.isEmpty(), "모델이 유효한 음성을 생성하지 못했습니다. 녹음과 대본을 확인해 주세요.");
            check(cancelled);
            update(progress, "생성한 음성을 WAV로 합성하는 중…");
            double duration;
            int referenceFramesReused;
            try (WavSink sink = new WavSink(wav)) {
                referenceFramesReused = decodeAudio(codes, generated.frames, sink, cancelled, progress, options);
                duration = sink.durationSeconds();
            }
            require(duration > 0, "완성된 음성이 비어 있습니다.");
            check(cancelled);
            success = true;
            long finished = System.nanoTime();
            Result result = new Result((finished - started) / 1e9, duration, generated.frames.size(), !generated.ended, seed,
                    (loaded - started) / 1e9, (codesFinished - loaded) / 1e9,
                    (finished - codesFinished) / 1e9, reusedSynthesis, referenceFramesReused, decoderReferenceBytes);
            update(progress, result.truncated ? "최대 생성 길이에 도달했습니다. 더 짧은 문장으로 다시 테스트해 주세요." : "음성 합성 완료");
            return result;
        } catch (Exception e) {
            releaseReferenceDecodeCache();
            if (cancelled.get()) throw new InterruptedIOException("음성 생성을 취소했습니다.");
            throw e;
        } finally {
            finishRun(options);
            if (!success) Files.deleteIfExists(wav.toPath());
        }
    }

    /** No Chinese number/date normalization is applied to Korean text. */
    public static String conditioned(String referenceText, String text) {
        if (referenceText == null || text == null || referenceText.trim().isEmpty() || text.trim().isEmpty()) throw new IllegalArgumentException("녹음 대본과 합성 문장이 필요합니다.");
        if (referenceText.contains("<|") || text.contains("<|")) throw new IllegalArgumentException("모델 제어 표시는 문장에 넣을 수 없습니다.");
        return "<|caption_begin|><|caption_end|><|accent_begin|><|accent_end|>" +
                "<|speaker_start|>None<|speaker_end|><|lang_begin|>Korean<|lang_end|>" + referenceText.trim() + " " + text.trim();
    }

    private static final class Generation {
        final List<long[]> frames = new ArrayList<>();
        boolean ended;
    }

    private Generation acousticFrames(long[] ids, long[][] reference, int prefixLength, AtomicBoolean cancelled,
                                      Progress progress, OrtSession.RunOptions options, long seed) throws Exception {
        FloatBuffer prefix = floats(prefixLength * WIDTH);
        for (long id : ids) textVectors.appendRow(Math.toIntExact(id), prefix);
        float[] sum = new float[WIDTH];
        for (long[] frame : reference) {
            Arrays.fill(sum, 0f);
            for (int book = 0; book < BOOKS; book++) audioVectors.addRow(book * AUDIO_VOCAB + (int) frame[book] + 1, sum);
            prefix.put(sum);
        }
        prefix.rewind();
        FloatBuffer noise = floats(BOOKS * AUDIO_VOCAB);
        Random random = new Random(seed);
        Generation generated = new Generation();
        OrtSession.Result languageState = null, audioState = null;
        try (OnnxTensor initialHidden = OnnxTensor.createTensor(environment, prefix, new long[]{1, prefixLength, WIDTH});
             OnnxTensor initialPast = zeros(new long[]{8, 2, 1, 2, 0, 64});
             OnnxTensor noiseInput = OnnxTensor.createTensor(environment, noise, new long[]{BOOKS, 1, AUDIO_VOCAB});
             OnnxTensor forbidEnd = OnnxTensor.createTensor(environment, new boolean[]{false});
             OnnxTensor permitEnd = OnnxTensor.createTensor(environment, new boolean[]{true})) {
            for (int frame = 0; frame < MAX_FRAMES; frame++) {
                check(cancelled);
                OnnxTensor hidden = audioState == null ? initialHidden : tensor(audioState, "next_hidden");
                OnnxTensor past = languageState == null ? initialPast : tensor(languageState, "present");
                long[] positions;
                if (frame == 0) {
                    positions = new long[prefixLength];
                    for (int i = 0; i < positions.length; i++) positions[i] = i;
                } else positions = new long[]{prefixLength + frame - 1L};
                OrtSession.Result nextLanguage;
                try (OnnxTensor positionTensor = integers(positions, new long[]{1, positions.length})) {
                    Map<String, OnnxTensor> inputs = new HashMap<>();
                    inputs.put("hidden", hidden); inputs.put("positions", positionTensor); inputs.put("past", past);
                    nextLanguage = languageModel.run(inputs, options);
                }
                if (audioState != null) { audioState.close(); audioState = null; }
                if (languageState != null) languageState.close();
                languageState = nextLanguage;
                check(cancelled);
                for (int i = 0; i < noise.capacity(); i++) noise.put(i, Math.max((float) -Math.log1p(-random.nextDouble()), Float.MIN_NORMAL));
                Map<String, OnnxTensor> acousticInput = new HashMap<>();
                acousticInput.put("hidden", tensor(languageState, "last_hidden"));
                acousticInput.put("noise", noiseInput);
                acousticInput.put("allow_eos", frame > model.getInt("min_frames") ? permitEnd : forbidEnd);
                audioState = audioModel.run(acousticInput, options);
                LongBuffer raw = tensor(audioState, "codes").getLongBuffer();
                require(raw.remaining() == BOOKS, "음성 코드 차원이 모델과 다릅니다.");
                long[] converted = new long[BOOKS];
                boolean stop = true;
                for (int book = 0; book < BOOKS; book++) {
                    long value = raw.get(book);
                    require(value >= 0 && value < AUDIO_VOCAB, "모델이 잘못된 음성 코드를 출력했습니다.");
                    stop &= value == 0;
                    converted[book] = Math.max(0L, Math.min(2047L, value - 1L));
                }
                if (stop) { generated.ended = true; break; }
                generated.frames.add(converted);
                if (frame % 8 == 0) update(progress, String.format(java.util.Locale.KOREA, "내 목소리로 문장을 만드는 중… 약 %.1f초 분량", generated.frames.size() * HOP / (double) SAMPLE_RATE));
            }
        } finally {
            if (languageState != null) languageState.close();
            if (audioState != null) audioState.close();
        }
        return generated;
    }

    private int decodeAudio(long[][] reference, List<long[]> generated, WavSink sink,
                             AtomicBoolean cancelled, Progress progress, OrtSession.RunOptions options) throws Exception {
        List<OnnxTensor> initialStates = new ArrayList<>();
        OrtSession.Result prior = null;
        boolean ownsPrior = false;
        int totalFrames = reference.length + generated.size();
        long keepFrom = (long) reference.length * HOP;
        long keepTo = (long) totalFrames * HOP - SAMPLE_RATE / 10;
        try {
            int reusedFrames = prepareReferenceDecode(reference, cancelled, options);
            prior = decoderReferenceState;
            if (prior == null) initialDecodeStates(initialStates);
            if (reusedFrames > 0) update(progress, "같은 목소리의 음성 준비 결과를 재사용하는 중…");
            for (int start = decoderReferenceFrames; start < totalFrames; start += DECODE_CHUNK) {
                check(cancelled);
                int count = Math.min(DECODE_CHUNK, totalFrames - start);
                OrtSession.Result next = decodeChunk(reference, generated, start, count, prior, initialStates, options);
                if (ownsPrior) prior.close();
                prior = next;
                ownsPrior = true;
                FloatBuffer pcm = tensor(next, "audio").getFloatBuffer();
                require(pcm.remaining() == count * HOP, "디코더의 음성 길이가 모델 설정과 다릅니다.");
                long chunkFrom = (long) start * HOP;
                int from = (int) Math.max(0, Math.min(pcm.remaining(), keepFrom - chunkFrom));
                int to = (int) Math.max(0, Math.min(pcm.remaining(), keepTo - chunkFrom));
                if (to > from) {
                    float[] segment = new float[to - from];
                    pcm.position(from); pcm.get(segment);
                    for (float sample : segment) require(Float.isFinite(sample), "디코더가 잘못된 오디오를 생성했습니다.");
                    sink.write(segment);
                }
                update(progress, "WAV 합성 중… " + Math.min(100, (start + count) * 100 / totalFrames) + "%");
            }
            return reusedFrames;
        } finally {
            if (ownsPrior && prior != null) prior.close();
            for (OnnxTensor state : initialStates) state.close();
        }
    }

    /** Keep exactly one voice prefix. No mixed reference/generated chunk enters this cache. */
    private int prepareReferenceDecode(long[][] reference, AtomicBoolean cancelled, OrtSession.RunOptions options) throws Exception {
        int completeFrames = reference.length / DECODE_CHUNK * DECODE_CHUNK;
        if (decoderReferenceState != null && Arrays.deepEquals(decoderReferenceCodes, reference)) return decoderReferenceFrames;
        releaseReferenceDecodeCache();
        if (completeFrames == 0) return 0;
        List<OnnxTensor> initialStates = new ArrayList<>();
        OrtSession.Result prior = null;
        try {
            initialDecodeStates(initialStates);
            for (int start = 0; start < completeFrames; start += DECODE_CHUNK) {
                check(cancelled);
                OrtSession.Result next = decodeChunk(reference, Collections.emptyList(), start, DECODE_CHUNK, prior, initialStates, options);
                if (prior != null) prior.close();
                prior = next;
            }
            check(cancelled);
            long[][] immutableKey = new long[reference.length][];
            for (int i = 0; i < reference.length; i++) immutableKey[i] = reference[i].clone();
            long bytes = 0;
            for (Map.Entry<String, OnnxValue> entry : prior) {
                OnnxTensor tensor = (OnnxTensor) entry.getValue();
                bytes = Math.addExact(bytes, Math.multiplyExact(tensor.getInfo().getNumElements(), 4L));
            }
            check(cancelled);
            decoderReferenceCodes = immutableKey;
            decoderReferenceFrames = completeFrames;
            decoderReferenceBytes = bytes;
            decoderReferenceState = prior;
            prior = null;
            return 0;
        } finally {
            if (prior != null) prior.close();
            for (OnnxTensor state : initialStates) state.close();
        }
    }

    private void initialDecodeStates(List<OnnxTensor> target) throws Exception {
        target.add(zeros(new long[]{8, 2, 1, 16, 0, 64}));
        JSONArray states = decoderMetadata.getJSONArray("states");
        for (int i = 0; i < states.length(); i++) {
            JSONArray dimensions = states.getJSONObject(i).getJSONArray("shape");
            long[] shape = new long[dimensions.length()];
            for (int j = 0; j < shape.length; j++) shape[j] = dimensions.getLong(j);
            target.add(zeros(shape));
        }
    }

    private OrtSession.Result decodeChunk(long[][] reference, List<long[]> generated, int start, int count,
                                         OrtSession.Result prior, List<OnnxTensor> initialStates,
                                         OrtSession.RunOptions options) throws Exception {
        long[] packed = new long[BOOKS * count];
        for (int i = 0; i < count; i++) {
            int index = start + i;
            long[] frame = index < reference.length ? reference[index] : generated.get(index - reference.length);
            for (int book = 0; book < BOOKS; book++) packed[book * count + i] = frame[book];
        }
        try (OnnxTensor codeTensor = integers(packed, new long[]{1, BOOKS, count});
             OnnxTensor offset = integers(new long[]{start}, new long[]{1})) {
            Map<String, OnnxTensor> inputs = new HashMap<>();
            inputs.put("codes", codeTensor); inputs.put("offset", offset);
            inputs.put("past", prior == null ? initialStates.get(0) : tensor(prior, "present"));
            int countStates = decoderMetadata.getJSONArray("states").length();
            for (int i = 0; i < countStates; i++) inputs.put("conv_" + i, prior == null ? initialStates.get(i + 1) : tensor(prior, "next_conv_" + i));
            return decoder.run(inputs, options);
        }
    }

    /** Serial-worker memory release; the next generation rebuilds the unchanged reference prefix. */
    public void releaseReferenceDecodeCache() {
        if (decoderReferenceState != null) decoderReferenceState.close();
        decoderReferenceState = null; decoderReferenceCodes = null;
        decoderReferenceFrames = 0; decoderReferenceBytes = 0;
    }

    private void loadSynthesis(AtomicBoolean cancelled, Progress progress) throws Exception {
        if (languageModel != null && audioModel != null && decoder != null) return;
        try {
            check(cancelled); update(progress, "한국어 토크나이저를 준비하는 중…");
            tokenizer = new BpeTokenizer(new File(root, "tokenizer.json"));
            check(cancelled);
            textVectors = new NpyEmbeddings(new File(root, "text_embeddings.npy"));
            audioVectors = new NpyEmbeddings(new File(root, "audio_embeddings.npy"));
            require(textVectors.rows == tokenizer.vocabularySize() && textVectors.columns == WIDTH && audioVectors.rows == BOOKS * AUDIO_VOCAB && audioVectors.columns == WIDTH, "토크나이저와 모델 임베딩 크기가 일치하지 않습니다.");
            try (OrtSession.SessionOptions options = sessionOptions()) {
                update(progress, "문장 생성 모델을 여는 중…");
                languageModel = environment.createSession(new File(root, "backbone.onnx").getAbsolutePath(), options);
                check(cancelled);
                audioModel = environment.createSession(new File(root, "depth_frame.onnx").getAbsolutePath(), options);
                check(cancelled); update(progress, "음성 합성 모델을 여는 중…");
                decoder = environment.createSession(new File(root, "codec_decoder_cached.onnx").getAbsolutePath(), options);
                check(cancelled);
            }
        } catch (Exception | OutOfMemoryError e) { releaseSynthesis(); throw e; }
    }

    private OrtSession.SessionOptions sessionOptions() throws OrtException {
        OrtSession.SessionOptions options = new OrtSession.SessionOptions();
        options.setIntraOpNumThreads(threads); options.setInterOpNumThreads(1);
        options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
        options.setCPUArenaAllocator(false);
        options.addConfigEntry("session.intra_op.allow_spinning", "0");
        options.addConfigEntry("session.inter_op.allow_spinning", "0");
        return options;
    }

    private OrtSession.RunOptions beginRun() throws Exception {
        synchronized (cancellationLock) {
            if (activeRun != null) throw new IllegalStateException("이미 실행 중인 작업이 있습니다.");
            activeRun = new OrtSession.RunOptions();
            return activeRun;
        }
    }
    private void finishRun(OrtSession.RunOptions options) {
        synchronized (cancellationLock) { if (activeRun == options) activeRun = null; options.close(); }
    }
    private void ensureOpen() throws IOException { if (closed) throw new IOException("음성 엔진이 닫혔습니다."); }
    private static void check(AtomicBoolean cancelled) throws InterruptedIOException {
        if (cancelled.get() || Thread.currentThread().isInterrupted()) throw new InterruptedIOException("작업을 취소했습니다.");
    }
    private static void validateReference(long[][] codes) throws IOException {
        require(codes != null && codes.length > 0 && codes.length <= 375, "참조 목소리 데이터가 없거나 너무 깁니다.");
        for (long[] row : codes) {
            require(row != null && row.length == BOOKS, "참조 목소리의 코드 개수가 다릅니다.");
            for (long code : row) require(code >= 0 && code < 2048, "참조 목소리 코드가 범위를 벗어났습니다.");
        }
    }
    private void verifyEncoder(File encoder, AtomicBoolean cancelled) throws Exception {
        require(encoder.isFile() && encoder.length() == ENCODER_BYTES, "참조 음성 모델 파일이 없거나 크기가 다릅니다.");
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (FileInputStream stream = new FileInputStream(encoder)) {
            byte[] block = new byte[1024 * 1024]; int length;
            while ((length = stream.read(block)) != -1) { check(cancelled); digest.update(block, 0, length); }
        }
        StringBuilder hash = new StringBuilder(64);
        for (byte b : digest.digest()) hash.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
        require(ENCODER_HASH.equals(hash.toString()), "참조 음성 모델 검증에 실패했습니다. 모델을 다시 받아 주세요.");
    }
    private static OnnxTensor tensor(OrtSession.Result output, String name) throws IOException {
        OnnxValue value = output.get(name).orElse(null);
        if (!(value instanceof OnnxTensor)) throw new IOException("모델 출력이 없습니다: " + name);
        return (OnnxTensor) value;
    }
    private OnnxTensor integers(long[] values, long[] shape) throws OrtException {
        LongBuffer buffer = ByteBuffer.allocateDirect(Math.multiplyExact(values.length, 8)).order(ByteOrder.nativeOrder()).asLongBuffer();
        buffer.put(values).rewind();
        return OnnxTensor.createTensor(environment, buffer, shape);
    }
    private OnnxTensor zeros(long[] shape) throws OrtException {
        long count = 1;
        for (long dimension : shape) count = Math.multiplyExact(count, dimension);
        return OnnxTensor.createTensor(environment, floats(Math.toIntExact(count)), shape);
    }
    private static FloatBuffer floats(int count) { return ByteBuffer.allocateDirect(Math.multiplyExact(count, 4)).order(ByteOrder.nativeOrder()).asFloatBuffer(); }
    private static JSONObject readJson(File file) throws Exception {
        if (file.length() > 1024 * 1024) throw new IOException("모델 설정 파일이 너무 큽니다.");
        return new JSONObject(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
    }
    private static void requireNumbers(JSONObject object, String[] keys, int[] values) throws Exception {
        for (int i = 0; i < keys.length; i++) require(object.getInt(keys[i]) == values[i], "호환되지 않는 모델 설정: " + keys[i]);
    }
    private static void require(boolean pass, String message) throws IOException { if (!pass) throw new IOException(message); }
    private static void update(Progress progress, String text) { if (progress != null) progress.update(text); }
    private void releaseSynthesis() {
        releaseReferenceDecodeCache();
        for (OrtSession session : new OrtSession[]{languageModel, audioModel, decoder}) if (session != null) try { session.close(); } catch (OrtException ignored) { }
        languageModel = null; audioModel = null; decoder = null;
        for (NpyEmbeddings matrix : new NpyEmbeddings[]{textVectors, audioVectors}) if (matrix != null) try { matrix.close(); } catch (IOException ignored) { }
        textVectors = null; audioVectors = null; tokenizer = null;
    }
    @Override public void close() { cancelCurrent(); releaseSynthesis(); closed = true; }
}
