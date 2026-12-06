import kr.happycall.voicelab.AudioFiles;
import kr.happycall.voicelab.VoiceProfiles;
import kr.happycall.voicelab.WavSink;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.atomic.AtomicBoolean;

/** Host checks for the portable WAVE, resampling and profile boundaries. No microphone/codec claim. */
public final class AudioUtilitiesSmoke {
    private static int checks;
    private static final AtomicBoolean CANCELLED = new AtomicBoolean(false);

    public static void main(String[] args) throws Exception {
        File directory = Files.createTempDirectory("voice-lab-audio-check-").toFile();
        float[] original = tone(24_000, 1.25, 997, 0.4);
        File wave = new File(directory, "roundtrip.wav");
        try (WavSink sink = new WavSink(wave)) {
            sink.write(original);
            require(Math.abs(sink.durationSeconds() - 1.25) < 1e-12, "writer duration");
        }
        byte[] bytes = Files.readAllBytes(wave.toPath());
        ByteBuffer header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        require(header.getInt(4) == bytes.length - 8, "RIFF size");
        require(header.getInt(40) == original.length * 2, "PCM data size");
        require(header.getInt(24) == 24_000 && header.getShort(22) == 1, "PCM rate and channels");
        float[] decoded = AudioFiles.readMono24k(wave, CANCELLED);
        require(decoded.length == original.length, "roundtrip duration is preserved");
        double difference = 0;
        for (int i = 0; i < decoded.length; i++) difference = Math.max(difference, Math.abs(decoded[i] - original[i]));
        require(difference < 0.00005, "PCM16 quantization error");

        float[] stereoSource = tone(48_000, 1.1, 1100, 0.35);
        File stereo = new File(directory, "stereo48.wav");
        writeStereo48(stereo, stereoSource);
        float[] converted = AudioFiles.readMono24k(stereo, CANCELLED);
        require(converted.length == 26_400, "stereo downmix/resample exact length");
        require(Math.abs(rms(converted, 500) - 0.35 * 0.75 / Math.sqrt(2)) < 0.001, "stereo mix and passband gain");

        float[] low = AudioFiles.resampleMono(tone(48_000, 1, 1000, 0.3), 48_000, CANCELLED);
        float[] high = AudioFiles.resampleMono(tone(48_000, 1, 18000, 0.3), 48_000, CANCELLED);
        require(Math.abs(rms(low, 200) - 0.3 / Math.sqrt(2)) < 0.001, "resampler preserves speech band");
        require(rms(high, 200) < 0.001, "resampler suppresses 18 kHz alias");

        File longWave = new File(directory, "too-long.wav");
        try (WavSink sink = new WavSink(longWave)) { sink.write(tone(24_000, 30 + 1.0 / 24_000, 300, 0.2)); }
        expectFailure(() -> AudioFiles.readMono24k(longWave, CANCELLED), "overlong input rejected without truncation");
        File truncated = new File(directory, "truncated.wav");
        Files.write(truncated.toPath(), java.util.Arrays.copyOf(bytes, bytes.length - 2));
        expectFailure(() -> AudioFiles.readMono24k(truncated, CANCELLED), "truncated WAV rejected");
        expectFailure(() -> AudioFiles.readMono24k(wave, new AtomicBoolean(true)), "cancelled import rejected");

        VoiceProfiles profiles = new VoiceProfiles(directory);
        long[][] codes = new long[375][16];
        for (int i = 0; i < codes.length; i++) for (int j = 0; j < 16; j++) codes[i][j] = (i * 16L + j) % 2048;
        String transcript = "충전이 안 되는 것은 아닙니다. 제 목소리로 문장 전체를 읽었습니다.";
        VoiceProfiles.Profile profile = profiles.save("내 목소리", transcript, codes);
        codes[0][0] = 999;
        require(profile.codes[0][0] == 0, "profile takes independent copy");
        VoiceProfiles.Profile restored = profiles.list().get(0);
        require(restored.transcript.equals(transcript), "exact Korean transcript and negation persist");
        require(restored.codes.length == 375 && restored.codes[374][15] == (374 * 16L + 15) % 2048, "all code frames persist");
        expectFailure(() -> profiles.save("bad", "문장", new long[376][16]), "376 frames rejected");
        long[][] invalidCodes = new long[1][16]; invalidCodes[0][0] = 2048;
        expectFailure(() -> profiles.save("bad", "문장", invalidCodes), "out-of-range code rejected");
        File json = new File(directory, "voice_profiles/" + profile.id + ".json");
        String encoded = Files.readString(json.toPath(), StandardCharsets.UTF_8);
        Files.writeString(json.toPath(), encoded.replace(VoiceProfiles.ENCODER_SHA256, "0000"), StandardCharsets.UTF_8);
        require(profiles.list().isEmpty() && profiles.getSkippedInvalidCount() == 1, "wrong encoder identity excluded");
        Files.writeString(json.toPath(), encoded, StandardCharsets.UTF_8);
        require(profiles.delete(profile) && profiles.list().isEmpty(), "profile deletion");
        System.out.println("PASS " + checks + " audio/profile boundary checks; fixtures: " + directory);
    }

    private static float[] tone(int rate, double seconds, double frequency, double amplitude) {
        float[] result = new float[(int) Math.round(rate * seconds)];
        for (int i = 0; i < result.length; i++) result[i] = (float) (amplitude * Math.sin(2 * Math.PI * frequency * i / rate));
        return result;
    }

    private static void writeStereo48(File file, float[] left) throws IOException {
        ByteBuffer wave = ByteBuffer.allocate(44 + left.length * 4).order(ByteOrder.LITTLE_ENDIAN);
        wave.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(wave.capacity() - 8);
        wave.put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16).putShort((short) 1).putShort((short) 2);
        wave.putInt(48_000).putInt(48_000 * 4).putShort((short) 4).putShort((short) 16);
        wave.put("data".getBytes(StandardCharsets.US_ASCII)).putInt(left.length * 4);
        for (float sample : left) wave.putShort((short) Math.round(sample * 32767)).putShort((short) Math.round(sample * 16383.5));
        Files.write(file.toPath(), wave.array());
    }

    private static double rms(float[] samples, int skip) {
        double sum = 0;
        for (int i = skip; i < samples.length - skip; i++) sum += samples[i] * (double) samples[i];
        return Math.sqrt(sum / (samples.length - skip * 2));
    }

    private static void require(boolean condition, String label) {
        if (!condition) throw new AssertionError(label);
        checks++;
    }

    private interface Throwing { void run() throws Exception; }

    private static void expectFailure(Throwing action, String label) throws Exception {
        try { action.run(); } catch (IOException | IllegalArgumentException expected) { checks++; return; }
        throw new AssertionError(label);
    }
}
