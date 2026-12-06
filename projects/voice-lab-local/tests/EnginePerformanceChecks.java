package kr.happycall.voicelab;

import ai.onnxruntime.OrtSession;
import java.io.File;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONArray;
import org.json.JSONObject;

/** Real-model host regression. Args: model directory, reference codes JSON, transcript, output directory. */
public final class EnginePerformanceChecks {
    private static final String TARGET = "충전 속도가 느려 불편하셨겠습니다. 잠시만 기다려 주시면 담당자에게 연결해 드리겠습니다.";
    private static final AtomicBoolean CANCELLED = new AtomicBoolean();

    public static void main(String[] args) throws Exception {
        File out = new File(args[3]);
        if (!out.isDirectory() && !out.mkdirs()) throw new AssertionError("Cannot create output directory");
        JSONArray raw = new JSONArray(Files.readString(new File(args[1]).toPath()));
        long[][] reference = new long[raw.length()][16];
        for (int i = 0; i < raw.length(); i++) for (int j = 0; j < 16; j++) reference[i][j] = raw.getJSONArray(i).getLong(j);
        String transcript = Files.readString(new File(args[2]).toPath()).trim();
        JSONObject report = new JSONObject();
        VoiceEngine.Progress logger = message -> System.out.println(message);
        try (VoiceEngine engine = new VoiceEngine(new File(args[0]), 4, logger)) {
            File cold = new File(out, "cold.wav");
            VoiceEngine.Result coldResult = engine.generate(TARGET, transcript, reference, cold, CANCELLED, logger);
            require(!coldResult.reusedSynthesis && !coldResult.reusedReferenceDecode, "Cold reuse flags");
            engine.releaseReferenceDecodeCache();
            File warmBaseline = new File(out, "warm-without-prefix-cache.wav");
            VoiceEngine.Result warmBaselineResult = engine.generate(TARGET, transcript, reference, warmBaseline, CANCELLED, logger);
            require(warmBaselineResult.reusedSynthesis && !warmBaselineResult.reusedReferenceDecode, "Warm baseline flags");
            File warmCache = new File(out, "warm-with-prefix-cache.wav");
            VoiceEngine.Result warmCacheResult = engine.generate(TARGET, transcript, reference, warmCache, CANCELLED, logger);
            require(warmCacheResult.reusedSynthesis && warmCacheResult.reusedReferenceDecode, "Warm cache flags");
            require(hash(cold).equals(hash(warmBaseline)) && hash(cold).equals(hash(warmCache)), "Cold/warm sample parity");
            report.put("cold", json(coldResult));
            report.put("already_warm_without_prefix_cache", json(warmBaselineResult));
            report.put("already_warm_with_prefix_cache", json(warmCacheResult));
            report.put("same_wav_sha256", hash(cold));

            // Directly exercise the actual decoder to isolate boundary/state ownership from random text generation.
            Method decode = VoiceEngine.class.getDeclaredMethod("decodeAudio", long[][].class, List.class,
                    WavSink.class, AtomicBoolean.class, VoiceEngine.Progress.class, OrtSession.RunOptions.class);
            decode.setAccessible(true);
            JSONArray boundaryCases = new JSONArray();
            int[] lengths = {15, 16, 17, 32, 35, reference.length};
            List<long[]> generated = new ArrayList<>();
            for (int i = 0; i < 21; i++) generated.add(reference[(i + 3) % reference.length].clone());
            for (int length : lengths) {
                long[][] selected = copy(reference, length);
                engine.releaseReferenceDecodeCache();
                File uncached = new File(out, "decoder-" + length + "-uncached.wav");
                File cached = new File(out, "decoder-" + length + "-cached.wav");
                require(decode(engine, decode, selected, generated, uncached) == 0, "First decode unexpectedly reused");
                int reused = decode(engine, decode, selected, generated, cached);
                require(reused == length / 16 * 16, "Wrong reusable prefix length");
                require(hash(uncached).equals(hash(cached)), "Decoder boundary parity: " + length);
                long[][] changed = copy(selected, selected.length);
                changed[0][0] = (changed[0][0] + 1) % 2048;
                File changedFirst = new File(out, "decoder-" + length + "-changed-first.wav");
                File changedAgain = new File(out, "decoder-" + length + "-changed-again.wav");
                require(decode(engine, decode, changed, generated, changedFirst) == 0, "Changed voice used old cache");
                require(decode(engine, decode, changed, generated, changedAgain) == length / 16 * 16, "Changed voice did not reuse own cache");
                require(hash(changedFirst).equals(hash(changedAgain)), "Changed voice parity: " + length);
                boundaryCases.put(new JSONObject().put("reference_frames", length).put("reused_frames", reused)
                        .put("same_samples", true).put("changed_voice_invalidated", true));
            }
            report.put("decoder_boundary_and_voice_cases", boundaryCases);

            File cancelledFile = new File(out, "cancelled.wav");
            CountDownLatch started = new CountDownLatch(1);
            AtomicReference<Throwable> unexpected = new AtomicReference<>();
            Thread worker = new Thread(() -> {
                try {
                    engine.generate(TARGET, transcript, reference, cancelledFile, CANCELLED, message -> {
                        if (message.startsWith("내 목소리로 문장을 만드는 중")) started.countDown();
                    });
                    unexpected.set(new AssertionError("Cancelled generation completed"));
                } catch (java.io.InterruptedIOException expected) { }
                catch (Throwable error) { unexpected.set(error); }
            });
            worker.start();
            require(started.await(45, TimeUnit.SECONDS), "Cancellation did not start");
            CANCELLED.set(true); engine.cancelCurrent();
            worker.join(15000);
            require(!worker.isAlive() && unexpected.get() == null && !cancelledFile.exists(), "Cancellation/cleanup failure: " + unexpected.get());
            CANCELLED.set(false);
            File resumed = new File(out, "after-cancel.wav");
            VoiceEngine.Result resumedResult = engine.generate(TARGET, transcript, reference, resumed, CANCELLED, logger);
            require(resumedResult.reusedSynthesis && !resumedResult.reusedReferenceDecode, "Cancellation should clear reference state");
            require(hash(cold).equals(hash(resumed)), "State contamination after cancellation");
            report.put("cancel_cleanup_and_restart", true);
            report.put("host_only_not_android", true);
            report.put("reference", "Official internal reference; not the user's voice");
            report.put("version", "0.1.3");
        }
        Files.writeString(new File(out, "performance.json").toPath(), report.toString(2));
        System.out.println("PASS " + report);
    }

    private static int decode(VoiceEngine engine, Method method, long[][] reference, List<long[]> generated, File file) throws Exception {
        try (WavSink sink = new WavSink(file); OrtSession.RunOptions options = new OrtSession.RunOptions()) {
            try { return (Integer) method.invoke(engine, reference, generated, sink, CANCELLED, null, options); }
            catch (InvocationTargetException error) { throw new Exception("Actual decoder failed", error.getCause()); }
        }
    }
    private static long[][] copy(long[][] input, int length) {
        long[][] result = new long[length][];
        for (int i = 0; i < length; i++) result[i] = input[i].clone();
        return result;
    }
    private static String hash(File file) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file.toPath()));
        StringBuilder result = new StringBuilder();
        for (byte value : digest) result.append(String.format(java.util.Locale.ROOT, "%02x", value & 255));
        return result.toString();
    }
    private static JSONObject json(VoiceEngine.Result result) {
        require(result.elapsedSeconds >= 0 && result.modelLoadSeconds >= 0 && result.textToCodesSeconds >= 0 && result.decodeSeconds >= 0, "Invalid timing");
        require(Math.abs(result.modelLoadSeconds + result.textToCodesSeconds + result.decodeSeconds - result.elapsedSeconds) < 0.000001, "Stage timing sum");
        return new JSONObject().put("elapsed_seconds", result.elapsedSeconds).put("audio_seconds", result.audioSeconds)
                .put("model_load_seconds", result.modelLoadSeconds).put("text_to_codes_seconds", result.textToCodesSeconds)
                .put("decode_seconds", result.decodeSeconds).put("reused_synthesis", result.reusedSynthesis)
                .put("reference_frames_reused", result.referenceFramesReused).put("reference_cache_tensor_bytes", result.referenceCacheBytes)
                .put("frames", result.frames).put("truncated", result.truncated);
    }
    private static void require(boolean value, String message) { if (!value) throw new AssertionError(message); }
}
