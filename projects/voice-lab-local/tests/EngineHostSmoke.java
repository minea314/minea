package kr.happycall.voicelab;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONArray;
import org.json.JSONObject;

/** Host smoke test. Pass model dir, mono24k float32LE reference, exact transcript file, output WAV, optional target text. */
public final class EngineHostSmoke {
    public static void main(String[] args) throws Exception {
        byte[] input = Files.readAllBytes(new File(args[1]).toPath());
        FloatBuffer source = ByteBuffer.wrap(input).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer();
        float[] pcm = new float[source.remaining()]; source.get(pcm);
        String transcript = Files.readString(new File(args[2]).toPath(), StandardCharsets.UTF_8).trim();
        AtomicBoolean cancelled = new AtomicBoolean();
        VoiceEngine.Progress logger = message -> System.out.println(System.currentTimeMillis() + " " + message);
        try (VoiceEngine engine = new VoiceEngine(new File(args[0]), 4, logger)) {
            long[][] codes = engine.registerVoice(pcm, cancelled, logger);
            System.out.println("REFERENCE_FRAMES=" + codes.length);
            JSONArray reference = new JSONArray();
            for (long[] row : codes) reference.put(new JSONArray(row));
            Files.writeString(new File(args[3] + ".reference-codes.json").toPath(), reference.toString(), StandardCharsets.UTF_8);
            String targetText = args.length > 4 ? args[4] : "안녕하세요. 수리 후 사용은 괜찮으신가요?";
            VoiceEngine.Result result = engine.generate(targetText, transcript, codes, new File(args[3]), cancelled, logger);
            JSONObject report = new JSONObject();
            report.put("provider", result.provider); report.put("elapsedSeconds", result.elapsedSeconds);
            report.put("audioSeconds", result.audioSeconds); report.put("frames", result.frames); report.put("truncated", result.truncated);
            report.put("requested_text", targetText);
            if (result.audioSeconds <= 0.5 || result.truncated) throw new AssertionError("Incomplete or empty synthesis: " + report);
            Files.writeString(new File(args[3] + ".result.json").toPath(), report.toString(2), StandardCharsets.UTF_8);
            System.out.println("SYNTHESIS=" + report);

            File cancelledOutput = new File(args[3] + ".cancelled.wav");
            CountDownLatch started = new CountDownLatch(1);
            AtomicReference<Throwable> unexpected = new AtomicReference<>();
            Thread worker = new Thread(() -> {
                try {
                    engine.generate("안녕하세요. 수리 후 사용 상태를 확인하기 위해 연락드렸습니다. 잠시 통화가 가능하실까요?", transcript, codes, cancelledOutput, cancelled, message -> {
                        logger.update(message);
                        if (message.startsWith("내 목소리로 문장을 만드는 중")) started.countDown();
                    });
                    unexpected.set(new AssertionError("Cancelled synthesis unexpectedly completed"));
                } catch (java.io.InterruptedIOException expected) {
                    System.out.println("CANCELLED=" + expected.getMessage());
                } catch (Throwable error) { unexpected.set(error); }
            });
            worker.start();
            if (!started.await(45, TimeUnit.SECONDS)) throw new AssertionError("Cancellation test did not start");
            Thread.sleep(30);
            long cancellationStart = System.nanoTime();
            cancelled.set(true); engine.cancelCurrent();
            worker.join(15000);
            if (worker.isAlive()) throw new AssertionError("Native cancellation did not stop within 15 seconds");
            if (unexpected.get() != null) throw new AssertionError("Cancellation failed", unexpected.get());
            if (cancelledOutput.exists()) throw new AssertionError("Cancelled output was not removed");
            System.out.println("CANCEL_MILLISECONDS=" + (System.nanoTime() - cancellationStart) / 1000000);
            System.out.println("PASS: real reference encoder, Korean-conditioned native synthesis, cancel cleanup");
        }
    }
}
