package kr.happycall.voicelab;

import kr.happycall.voicelab.audio.Sonic;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.atomic.AtomicBoolean;

/** Local, bounded post-processing of an original generated WAV. Never changes the source. */
public final class VoiceAudioEffects {
    public static final int SAMPLE_RATE = 24_000;
    public static final int MAX_INPUT_SECONDS = 40;
    private static final int CHUNK_SAMPLES = 480; // 20 ms control updates.
    private static final int MAX_INPUT_SAMPLES = SAMPLE_RATE * MAX_INPUT_SECONDS;
    private static final int MAX_OUTPUT_SAMPLES = SAMPLE_RATE * 51;

    private VoiceAudioEffects() { }

    public static final class Settings {
        public static final Settings DEFAULT = new Settings(1f, 0f, 0f);
        public final float speed;
        public final float pitchSemitones;
        public final float endLiftSemitones;

        public Settings(float speed, float pitchSemitones, float endLiftSemitones) {
            if (!Float.isFinite(speed) || speed < 0.80f || speed > 1.30f) {
                throw new IllegalArgumentException("말하기 속도는 0.80~1.30배로 설정해 주세요.");
            }
            if (!Float.isFinite(pitchSemitones) || pitchSemitones < -3f || pitchSemitones > 3f) {
                throw new IllegalArgumentException("목소리 높이는 -3~+3 반음으로 설정해 주세요.");
            }
            if (!Float.isFinite(endLiftSemitones) || endLiftSemitones < 0f || endLiftSemitones > 1.5f) {
                throw new IllegalArgumentException("끝부분 높이 보정은 0~1.5 반음으로 설정해 주세요.");
            }
            this.speed = speed;
            this.pitchSemitones = pitchSemitones == 0f ? 0f : pitchSemitones;
            this.endLiftSemitones = endLiftSemitones == 0f ? 0f : endLiftSemitones;
        }

        public boolean isIdentity() {
            return speed == 1f && pitchSemitones == 0f && endLiftSemitones == 0f;
        }

        public boolean sameAs(Settings other) {
            return other != null && speed == other.speed
                    && pitchSemitones == other.pitchSemitones
                    && endLiftSemitones == other.endLiftSemitones;
        }

        @Override public boolean equals(Object other) {
            return other instanceof Settings && sameAs((Settings) other);
        }

        @Override public int hashCode() {
            int hash = Float.floatToIntBits(speed);
            hash = 31 * hash + Float.floatToIntBits(pitchSemitones);
            return 31 * hash + Float.floatToIntBits(endLiftSemitones);
        }
    }

    public static final class Result {
        public final File file;
        public final double audioSeconds;
        public final double elapsedSeconds;
        public final boolean changed;
        public final Settings settings;

        private Result(File file, double audioSeconds, long started, boolean changed, Settings settings) {
            this.file = file;
            this.audioSeconds = audioSeconds;
            this.elapsedSeconds = (System.nanoTime() - started) / 1_000_000_000.0;
            this.changed = changed;
            this.settings = settings;
        }
    }

    /**
     * Always pass the unmodified generated WAV as original. At neutral settings returns it
     * byte-exactly without creating destination. Successful non-neutral processing atomically
     * replaces destination; cancellation/error leaves an existing destination intact.
     * Call off the UI thread. No neural inference or network operation occurs here.
     */
    public static Result process(File original, File destination, Settings settings,
                                 AtomicBoolean cancelled) throws IOException {
        long started = System.nanoTime();
        if (original == null || destination == null || settings == null) {
            throw new IllegalArgumentException("원본 음성과 조절 설정이 필요합니다.");
        }
        checkCancelled(cancelled);
        int totalSamples = validateOriginal(original);
        if (settings.isIdentity()) {
            checkCancelled(cancelled);
            return new Result(original, totalSamples / (double) SAMPLE_RATE, started, false, settings);
        }
        if (original.getCanonicalFile().equals(destination.getCanonicalFile())) {
            throw new IOException("원본 합성 음성은 덮어쓸 수 없습니다.");
        }
        File parent = destination.getAbsoluteFile().getParentFile();
        if (parent == null || (!parent.isDirectory() && !parent.mkdirs())) {
            throw new IOException("조절한 음성을 저장할 폴더를 만들 수 없습니다.");
        }
        File temporary = File.createTempFile("voice-adjust-", ".part", parent);
        boolean committed = false;
        double seconds;
        try {
            Sonic sonic = new Sonic(SAMPLE_RATE, 1);
            sonic.setSpeed(settings.speed);
            sonic.setPitch(pitchAt(settings, 0.0));
            sonic.setRate(1f);
            sonic.setVolume(1f);
            // Sonic's fixed-rate resampler retains phase counters for a constant pitch.
            // Its vocal-chord path supports the gradual control changes used by end lift.
            sonic.setChordPitch(settings.endLiftSemitones != 0f);
            sonic.setQuality(0); // Upstream's efficient speech-oriented pitch search.
            short[] inputPcm = new short[CHUNK_SAMPLES];
            short[] outputPcm = new short[4096];
            byte[] inputBytes = new byte[CHUNK_SAMPLES * 2];
            int written = 0;
            try (BufferedInputStream input = new BufferedInputStream(new FileInputStream(original));
                 WavSink sink = new WavSink(temporary)) {
                readFully(input, new byte[44], 44);
                int position = 0;
                while (position < totalSamples) {
                    checkCancelled(cancelled);
                    int count = Math.min(CHUNK_SAMPLES, totalSamples - position);
                    readFully(input, inputBytes, count * 2);
                    for (int i = 0; i < count; i++) {
                        inputPcm[i] = (short) ((inputBytes[i * 2] & 255) | (inputBytes[i * 2 + 1] << 8));
                    }
                    double fraction = (position + count * 0.5) / totalSamples;
                    sonic.setPitch(pitchAt(settings, fraction));
                    sonic.writeShortToStream(inputPcm, count);
                    written += drain(sonic, outputPcm, sink, written, cancelled);
                    position += count;
                }
                checkCancelled(cancelled);
                sonic.flushStream();
                written += drain(sonic, outputPcm, sink, written, cancelled);
                if (written == 0) throw new IOException("조절한 음성에 오디오가 없습니다.");
                seconds = sink.durationSeconds();
            }
            checkCancelled(cancelled);
            Files.move(temporary.toPath(), destination.toPath(),
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            committed = true;
            return new Result(destination, seconds, started, true, settings);
        } finally {
            if (!committed) Files.deleteIfExists(temporary.toPath());
        }
    }

    private static float pitchAt(Settings settings, double fraction) {
        // A smooth ramp over the final 35% of the original audio timeline. This does not
        // detect linguistic phrase ends or diagnose pitch droop; the control is experimental.
        double progress = Math.max(0.0, Math.min(1.0, (fraction - 0.65) / 0.35));
        double curve = progress * progress * (3.0 - 2.0 * progress);
        return (float) Math.pow(2.0, (settings.pitchSemitones + settings.endLiftSemitones * curve) / 12.0);
    }

    private static int drain(Sonic sonic, short[] pcm, WavSink sink, int alreadyWritten,
                             AtomicBoolean cancelled) throws IOException {
        int total = 0;
        int count;
        while ((count = sonic.readShortFromStream(pcm, pcm.length)) > 0) {
            checkCancelled(cancelled);
            if (alreadyWritten + total + count > MAX_OUTPUT_SAMPLES) {
                throw new IOException("조절한 음성의 길이가 허용 범위를 초과했습니다.");
            }
            float[] converted = new float[count];
            for (int i = 0; i < count; i++) {
                converted[i] = pcm[i] / (pcm[i] < 0 ? 32768f : 32767f);
            }
            sink.write(converted);
            total += count;
        }
        return total;
    }

    /** Reads only the app's canonical PCM16 WAVE layout, not arbitrary imported media. */
    private static int validateOriginal(File source) throws IOException {
        long size = source.length();
        if (!source.isFile() || size < 46 || size > 44L + MAX_INPUT_SAMPLES * 2L) {
            throw new IOException("조절할 원본 합성 음성이 없거나 40초를 초과합니다.");
        }
        byte[] header = new byte[44];
        try (BufferedInputStream input = new BufferedInputStream(new FileInputStream(source))) {
            readFully(input, header, header.length);
        }
        long dataBytes = uint32(header, 40);
        if (!tag(header, 0, "RIFF") || !tag(header, 8, "WAVE") || !tag(header, 12, "fmt ")
                || uint32(header, 4) != size - 8 || uint32(header, 16) != 16
                || uint16(header, 20) != 1 || uint16(header, 22) != 1
                || uint32(header, 24) != SAMPLE_RATE || uint32(header, 28) != SAMPLE_RATE * 2L
                || uint16(header, 32) != 2 || uint16(header, 34) != 16 || !tag(header, 36, "data")
                || dataBytes != size - 44 || dataBytes % 2 != 0) {
            throw new IOException("이 앱에서 생성한 24 kHz 모노 PCM16 WAV만 조절할 수 있습니다.");
        }
        return (int) (dataBytes / 2);
    }

    private static boolean tag(byte[] bytes, int offset, String tag) {
        for (int i = 0; i < 4; i++) if ((bytes[offset + i] & 255) != tag.charAt(i)) return false;
        return true;
    }

    private static int uint16(byte[] bytes, int offset) {
        return (bytes[offset] & 255) | ((bytes[offset + 1] & 255) << 8);
    }

    private static long uint32(byte[] bytes, int offset) {
        return uint16(bytes, offset) | ((long) uint16(bytes, offset + 2) << 16);
    }

    private static void readFully(BufferedInputStream input, byte[] target, int count) throws IOException {
        int read = 0;
        while (read < count) {
            int next = input.read(target, read, count - read);
            if (next < 0) throw new IOException("원본 합성 음성이 완전히 저장되지 않았습니다.");
            read += next;
        }
    }

    private static void checkCancelled(AtomicBoolean cancelled) throws InterruptedIOException {
        if ((cancelled != null && cancelled.get()) || Thread.currentThread().isInterrupted()) {
            throw new InterruptedIOException("음성 조절을 취소했습니다.");
        }
    }
}
