package kr.happycall.voicelab;

import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/** Host acoustic checks of the real DSP, output-file invariants and cancellation. */
public final class VoiceAudioEffectsChecks {
    private static final int RATE = 24_000;
    private static int checks;
    private static final List<String> observations = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        File dir = new File(args[0]);
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Cannot create fixture dir");
        File original = new File(dir, "original.wav");
        tone(original, 4.0, 180.0);
        byte[] originalBytes = Files.readAllBytes(original.toPath());
        File identityDestination = new File(dir, "identity-unused.wav");
        VoiceAudioEffects.Result identity = VoiceAudioEffects.process(original, identityDestination,
                VoiceAudioEffects.Settings.DEFAULT, new AtomicBoolean());
        require(identity.file.equals(original) && !identity.changed && !identityDestination.exists(), "identity exact original");
        require(Arrays.equals(originalBytes, Files.readAllBytes(original.toPath())), "original untouched by identity");
        checkTone(original, dir, "slow", 0.8f, 0f, 0f, 4.0 / 0.8, 180.0);
        checkTone(original, dir, "fast", 1.3f, 0f, 0f, 4.0 / 1.3, 180.0);
        checkTone(original, dir, "pitch_up", 1f, 3f, 0f, 4.0, 180.0 * Math.pow(2, 3.0 / 12));
        checkTone(original, dir, "pitch_down", 1f, -3f, 0f, 4.0, 180.0 * Math.pow(2, -3.0 / 12));
        checkTone(original, dir, "combined", 1.2f, 1.5f, 0f, 4.0 / 1.2, 180.0 * Math.pow(2, 1.5 / 12));

        File lifted = new File(dir, "lifted.wav");
        VoiceAudioEffects.Result lift = VoiceAudioEffects.process(original, lifted,
                new VoiceAudioEffects.Settings(1f, 0f, 1.5f), new AtomicBoolean());
        float[] liftPcm = pcm(lifted);
        double early = frequency(liftPcm, 0.5, 1.5);
        double late = frequency(liftPcm, 3.5, 3.9);
        double adjacentJump = maxAdjacentJump(liftPcm);
        require(Math.abs(lift.audioSeconds - 4.0) < 0.08, "tail lift duration remains within two percent");
        require(Math.abs(early - 180) < 2.0 && late > early + 10 && late < 199, "tail lift changes end pitch, not beginning");
        require(adjacentJump < 0.13, "tail lift has no large sample discontinuity on harmonic fixture");
        observations.add(String.format(Locale.ROOT,
                "{\"case\":\"tail_lift\",\"seconds\":%.6f,\"early_hz\":%.3f,\"late_hz\":%.3f,\"max_adjacent_jump\":%.6f,\"elapsed_ms\":%.3f}",
                lift.audioSeconds, early, late, adjacentJump, lift.elapsedSeconds * 1000));

        File maximum = new File(dir, "forty_seconds.wav");
        tone(maximum, 40.0, 180.0);
        VoiceAudioEffects.Result longest = VoiceAudioEffects.process(maximum, new File(dir, "fifty_seconds.wav"),
                new VoiceAudioEffects.Settings(0.8f, -3f, 1.5f), new AtomicBoolean());
        require(Math.abs(longest.audioSeconds - 50.0) < 0.5, "40 sec source can produce approximately 50 sec adjusted output");
        observations.add(String.format(Locale.ROOT,
                "{\"case\":\"maximum\",\"seconds\":%.6f,\"elapsed_ms\":%.3f}", longest.audioSeconds, longest.elapsedSeconds * 1000));

        if (args.length > 1) {
            File speech = new File(args[1]);
            byte[] speechBefore = Files.readAllBytes(speech.toPath());
            VoiceAudioEffects.Result adjustedSpeech = VoiceAudioEffects.process(speech, new File(dir, "actual-speech-adjusted.wav"),
                    new VoiceAudioEffects.Settings(1.1f, 0.5f, 0.5f), new AtomicBoolean());
            float[] speechPcm = pcm(adjustedSpeech.file);
            double sum = 0, peak = 0;
            int clipped = 0;
            for (float value : speechPcm) {
                sum += value * (double)value;
                peak = Math.max(peak, Math.abs(value));
                if (Math.abs(value) >= 0.999f) clipped++;
            }
            double rms = Math.sqrt(sum / speechPcm.length);
            require(rms > 0.0001 && peak > 0.001, "real model speech remains non-silent after adjustment");
            require(Arrays.equals(speechBefore, Files.readAllBytes(speech.toPath())), "real model original remains unchanged");
            observations.add(String.format(Locale.ROOT,
                    "{\"case\":\"actual_model_speech\",\"seconds\":%.6f,\"rms\":%.6f,\"peak\":%.6f,\"clipped_samples\":%d,\"elapsed_ms\":%.3f}",
                    adjustedSpeech.audioSeconds, rms, peak, clipped, adjustedSpeech.elapsedSeconds * 1000));
        }

        File existing = new File(dir, "existing-destination.wav");
        byte[] sentinel = {1,2,3,4,5};
        Files.write(existing.toPath(), sentinel);
        AtomicBoolean cancelled = new AtomicBoolean(true);
        expectCancelled(() -> VoiceAudioEffects.process(original, existing, new VoiceAudioEffects.Settings(1.1f, 0f, 0f), cancelled));
        require(Arrays.equals(sentinel, Files.readAllBytes(existing.toPath())), "precancel preserves existing destination");
        AtomicBoolean midCancel = new AtomicBoolean();
        Thread canceller = new Thread(() -> {
            try { Thread.sleep(10); } catch (InterruptedException ignored) { }
            midCancel.set(true);
        });
        canceller.start();
        expectCancelled(() -> VoiceAudioEffects.process(maximum, existing, new VoiceAudioEffects.Settings(0.8f, 3f, 1.5f), midCancel));
        canceller.join();
        require(Arrays.equals(sentinel, Files.readAllBytes(existing.toPath())), "mid-cancel preserves existing destination");
        require(Arrays.equals(originalBytes, Files.readAllBytes(original.toPath())), "all transforms preserve original bytes");
        require(dir.listFiles((parent, name) -> name.endsWith(".part")).length == 0, "cancel removes partial files");
        expectIOException(() -> VoiceAudioEffects.process(original, original, new VoiceAudioEffects.Settings(1.1f, 0f, 0f), new AtomicBoolean()));

        File malformed = new File(dir, "malformed.wav");
        byte[] badHeader = originalBytes.clone();
        badHeader[24] = 0;
        Files.write(malformed.toPath(), badHeader);
        expectIOException(() -> VoiceAudioEffects.process(malformed, existing, new VoiceAudioEffects.Settings(1.1f, 0f, 0f), new AtomicBoolean()));
        File tooLong = new File(dir, "over-limit.wav");
        tone(tooLong, 40.0 + 1.0 / RATE, 180);
        expectIOException(() -> VoiceAudioEffects.process(tooLong, existing, VoiceAudioEffects.Settings.DEFAULT, new AtomicBoolean()));
        expectInvalid(() -> new VoiceAudioEffects.Settings(Float.NaN, 0f, 0f));
        expectInvalid(() -> new VoiceAudioEffects.Settings(0f, 0f, 0f));
        expectInvalid(() -> new VoiceAudioEffects.Settings(1f, Float.POSITIVE_INFINITY, 0f));
        expectInvalid(() -> new VoiceAudioEffects.Settings(1f, 3.1f, 0f));
        expectInvalid(() -> new VoiceAudioEffects.Settings(1f, 0f, -0.1f));
        require(new VoiceAudioEffects.Settings(1f, -0f, 0f).equals(VoiceAudioEffects.Settings.DEFAULT), "settings normalize signed zero");
        System.out.println("{\"checks_passed\":" + checks + ",\"physical_phone_tested\":false,\"observations\":[" + String.join(",", observations) + "]}");
    }

    private static void checkTone(File original, File dir, String name, float speed, float pitch, float endLift,
                                  double seconds, double hz) throws Exception {
        File adjusted = new File(dir, name + ".wav");
        VoiceAudioEffects.Result result = VoiceAudioEffects.process(original, adjusted,
                new VoiceAudioEffects.Settings(speed, pitch, endLift), new AtomicBoolean());
        float[] samples = pcm(adjusted);
        double frequency = frequency(samples, 0.4, Math.min(result.audioSeconds - 0.3, 2.6));
        require(result.changed && result.file.equals(adjusted), name + " uses completed adjusted file");
        require(Math.abs(result.audioSeconds - seconds) < 0.06, name + " duration");
        require(Math.abs(frequency - hz) < 2.0, name + " independent pitch");
        observations.add(String.format(Locale.ROOT,
                "{\"case\":\"%s\",\"seconds\":%.6f,\"expected_seconds\":%.6f,\"hz\":%.3f,\"expected_hz\":%.3f,\"elapsed_ms\":%.3f}",
                name, result.audioSeconds, seconds, frequency, hz, result.elapsedSeconds * 1000));
    }

    private static void tone(File file, double seconds, double hz) throws Exception {
        float[] samples = new float[(int)Math.round(seconds * RATE)];
        for (int i = 0; i < samples.length; i++) {
            double phase = 2 * Math.PI * hz * i / RATE;
            samples[i] = (float) (0.22 * Math.sin(phase) + 0.07 * Math.sin(phase * 2) + 0.03 * Math.sin(phase * 3));
        }
        try (WavSink sink = new WavSink(file)) { sink.write(samples); }
    }

    private static float[] pcm(File file) throws Exception {
        byte[] wave = Files.readAllBytes(file.toPath());
        ByteBuffer buffer = ByteBuffer.wrap(wave).order(ByteOrder.LITTLE_ENDIAN);
        require(buffer.getInt(24) == RATE && buffer.getShort(22) == 1 && buffer.getShort(34) == 16, "adjusted WAV format");
        require(buffer.getInt(40) == wave.length - 44, "adjusted WAV data length");
        float[] result = new float[(wave.length - 44) / 2];
        buffer.position(44);
        for (int i = 0; i < result.length; i++) result[i] = buffer.getShort() / 32768f;
        return result;
    }

    private static double frequency(float[] samples, double start, double end) {
        int from = Math.max(1, (int)(start * RATE)), to = Math.min(samples.length, (int)(end * RATE));
        double first = -1, last = -1;
        int crossings = 0;
        for (int i = from; i < to; i++) {
            if (samples[i-1] <= 0 && samples[i] > 0) {
                double pos = i - 1 - samples[i-1] / (double)(samples[i] - samples[i-1]);
                if (first < 0) first = pos;
                last = pos;
                crossings++;
            }
        }
        if (crossings < 2) throw new AssertionError("Insufficient waveform cycles");
        return (crossings - 1) * RATE / (last - first);
    }

    private static double maxAdjacentJump(float[] pcm) {
        double max = 0;
        for (int i = 1; i < pcm.length; i++) max = Math.max(max, Math.abs(pcm[i] - pcm[i-1]));
        return max;
    }

    private interface Work { void run() throws Exception; }
    private static void expectCancelled(Work work) throws Exception {
        try { work.run(); throw new AssertionError("Expected cancellation"); }
        catch (InterruptedIOException expected) { checks++; }
    }
    private static void expectIOException(Work work) throws Exception {
        try { work.run(); throw new AssertionError("Expected IOException"); }
        catch (IOException expected) { checks++; }
    }
    private static void expectInvalid(Work work) throws Exception {
        try { work.run(); throw new AssertionError("Expected invalid setting"); }
        catch (IllegalArgumentException expected) { checks++; }
    }
    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
    }
}
