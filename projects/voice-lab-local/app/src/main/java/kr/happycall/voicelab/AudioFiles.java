package kr.happycall.voicelab;

import android.content.Context;
import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/** Local audio import: bounded input, complete decoding, downmixing and resampling. */
public final class AudioFiles {
    public static final int SAMPLE_RATE = 24_000;
    public static final int MAX_SECONDS = 30;
    public static final long MAX_INPUT_BYTES = 20L * 1024 * 1024;
    private static final int MAX_CHANNELS = 8;
    private static final int MAX_RATE = 192_000;

    private AudioFiles() { }

    public static float[] readMono24k(Context context, Uri uri, AtomicBoolean cancelled) throws IOException {
        checkCancelled(cancelled);
        File temporary = File.createTempFile("voice-import-", ".audio", context.getCacheDir());
        try {
            try (InputStream input = context.getContentResolver().openInputStream(uri)) {
                if (input == null) throw new IOException("선택한 음성 파일을 열 수 없습니다.");
                try (FileOutputStream output = new FileOutputStream(temporary)) {
                    byte[] buffer = new byte[32_768];
                    long total = 0;
                    int count;
                    while ((count = input.read(buffer)) != -1) {
                        checkCancelled(cancelled);
                        total += count;
                        if (total > MAX_INPUT_BYTES) throw new IOException("음성 파일은 20 MiB 이하로 선택해 주세요.");
                        output.write(buffer, 0, count);
                    }
                }
            }
            return readMono24k(temporary, cancelled);
        } finally {
            temporary.delete();
        }
    }

    public static float[] read(File file, AtomicBoolean cancelled) throws IOException {
        return readMono24k(file, cancelled);
    }

    public static float[] readMono24k(File file, AtomicBoolean cancelled) throws IOException {
        checkCancelled(cancelled);
        if (!file.isFile() || file.length() == 0) throw new IOException("읽을 수 있는 음성 파일이 없습니다.");
        if (file.length() > MAX_INPUT_BYTES) throw new IOException("음성 파일은 20 MiB 이하로 선택해 주세요.");
        Decoded decoded = isWave(file) ? decodeWave(file, cancelled) : decodeMedia(file, cancelled);
        double seconds = decoded.samples.length / (double) decoded.rate;
        if (seconds < 1.0) throw new IOException("참조 음성은 1초 이상이어야 합니다. 10–20초를 권장합니다.");
        if (seconds > MAX_SECONDS) throw new IOException("참조 음성은 30초 이하여야 합니다. 문장을 자르지 않은 짧은 파일을 선택해 주세요.");
        float[] result = resampleMono(decoded.samples, decoded.rate, cancelled);
        Quality quality = analyze(result);
        if (quality.peak < 0.0003f || quality.rms < 0.00003) {
            throw new IOException("거의 무음인 녹음입니다. 마이크 가까이에서 문장을 다시 읽어 주세요.");
        }
        return result;
    }

    public static final class Quality {
        public final double durationSeconds;
        public final double rms;
        public final float peak;
        public final double clippedFraction;

        private Quality(double durationSeconds, double rms, float peak, double clippedFraction) {
            this.durationSeconds = durationSeconds;
            this.rms = rms;
            this.peak = peak;
            this.clippedFraction = clippedFraction;
        }

        /** Advisory only: this is a signal-level check, not a speech recognition result. */
        public String warning() {
            if (clippedFraction > 0.01) return "소리가 찌그러질 수 있습니다. 마이크에서 조금 떨어져 다시 녹음하면 좋습니다.";
            if (rms < 0.008) return "녹음 소리가 작습니다. 조용한 곳에서 마이크 가까이 다시 녹음하면 좋습니다.";
            return "";
        }
    }

    public static Quality analyze(float[] samples) {
        double sum = 0;
        float peak = 0;
        int clipped = 0;
        for (float sample : samples) {
            float magnitude = Math.abs(sample);
            peak = Math.max(peak, magnitude);
            sum += sample * (double) sample;
            if (magnitude >= 0.999f) clipped++;
        }
        int count = samples.length;
        return new Quality(count / (double) SAMPLE_RATE, count == 0 ? 0 : Math.sqrt(sum / count),
                peak, count == 0 ? 0 : clipped / (double) count);
    }

    private static final class Decoded {
        final float[] samples;
        final int rate;
        Decoded(float[] samples, int rate) { this.samples = samples; this.rate = rate; }
    }

    private static boolean isWave(File file) throws IOException {
        if (file.length() < 12) return false;
        byte[] header = new byte[12];
        try (FileInputStream input = new FileInputStream(file)) {
            int offset = 0;
            while (offset < header.length) {
                int count = input.read(header, offset, header.length - offset);
                if (count < 0) return false;
                offset += count;
            }
        }
        return fourcc(header, 0, "RIFF") && fourcc(header, 8, "WAVE");
    }

    private static boolean fourcc(byte[] bytes, int offset, String expected) {
        for (int i = 0; i < 4; i++) if ((bytes[offset + i] & 255) != expected.charAt(i)) return false;
        return true;
    }

    private static Decoded decodeWave(File file, AtomicBoolean cancelled) throws IOException {
        try (RandomAccessFile input = new RandomAccessFile(file, "r")) {
            input.seek(4);
            long riffSize = uint32(input);
            long end = riffSize + 8;
            if (end > input.length() || end < 12) throw new IOException("WAV 파일이 완전히 저장되지 않았습니다.");
            int formatTag = -1, channels = 0, rate = 0, bits = 0, blockAlign = 0;
            List<long[]> data = new ArrayList<>();
            long offset = 12;
            while (offset + 8 <= end) {
                checkCancelled(cancelled);
                input.seek(offset);
                byte[] tag = new byte[4];
                input.readFully(tag);
                long size = uint32(input);
                long body = offset + 8;
                long next = body + size + (size & 1);
                if (body + size > end || next <= offset) throw new IOException("WAV 파일의 구간 크기가 올바르지 않습니다.");
                if (fourcc(tag, 0, "fmt ")) {
                    if (formatTag != -1 || size < 16) throw new IOException("WAV 오디오 형식이 올바르지 않습니다.");
                    formatTag = uint16(input);
                    channels = uint16(input);
                    long sampleRate = uint32(input);
                    if (sampleRate > Integer.MAX_VALUE) throw new IOException("WAV 샘플레이트가 올바르지 않습니다.");
                    rate = (int) sampleRate;
                    uint32(input); // Byte rate; the frame format below is authoritative.
                    blockAlign = uint16(input);
                    bits = uint16(input);
                    if (formatTag == 0xfffe) {
                        if (size < 40 || uint16(input) < 22) throw new IOException("확장 WAV 형식이 올바르지 않습니다.");
                        int validBits = uint16(input);
                        uint32(input); // Channel mask.
                        long subtype = uint32(input);
                        byte[] guidTail = new byte[12];
                        input.readFully(guidTail);
                        byte[] pcmGuidTail = {0, 0, 16, 0, (byte) 128, 0, 0, (byte) 170, 0, 56, (byte) 155, 113};
                        if (!Arrays.equals(guidTail, pcmGuidTail) || (subtype != 1 && subtype != 3)) {
                            throw new IOException("이 확장 WAV 코덱은 지원하지 않습니다. PCM WAV 또는 M4A를 선택해 주세요.");
                        }
                        if (validBits <= 0 || validBits > bits) throw new IOException("WAV 비트 깊이가 올바르지 않습니다.");
                        formatTag = (int) subtype;
                    }
                } else if (fourcc(tag, 0, "data")) {
                    data.add(new long[]{body, size});
                }
                offset = next;
            }
            validateFormat(rate, channels);
            if (formatTag != 1 && formatTag != 3) throw new IOException("압축 WAV는 지원하지 않습니다. PCM WAV 또는 M4A를 선택해 주세요.");
            if (bits != 8 && bits != 16 && bits != 24 && bits != 32) throw new IOException("지원하지 않는 WAV 비트 깊이입니다.");
            if (formatTag == 3 && bits != 32) throw new IOException("부동소수점 WAV는 32비트만 지원합니다.");
            int bytesPerSample = bits / 8;
            if (blockAlign != channels * bytesPerSample) throw new IOException("WAV 프레임 크기가 올바르지 않습니다.");
            if (data.isEmpty()) throw new IOException("WAV 파일에 음성 데이터가 없습니다.");
            long frameCount = 0;
            for (long[] chunk : data) {
                if (chunk[1] % blockAlign != 0) throw new IOException("WAV 음성 프레임이 잘렸습니다.");
                frameCount += chunk[1] / blockAlign;
            }
            if (frameCount > (long) rate * MAX_SECONDS) throw new IOException("참조 음성은 30초 이하여야 합니다.");
            float[] mono = new float[(int) frameCount];
            byte[] buffer = new byte[4096 * blockAlign];
            int target = 0;
            for (long[] chunk : data) {
                input.seek(chunk[0]);
                long remaining = chunk[1];
                while (remaining > 0) {
                    checkCancelled(cancelled);
                    int count = (int) Math.min(remaining, buffer.length);
                    input.readFully(buffer, 0, count);
                    ByteBuffer pcm = ByteBuffer.wrap(buffer, 0, count).order(ByteOrder.LITTLE_ENDIAN);
                    for (int frame = 0; frame < count / blockAlign; frame++) {
                        double sum = 0;
                        for (int channel = 0; channel < channels; channel++) {
                            sum += readSample(pcm, formatTag == 3 ? AudioFormat.ENCODING_PCM_FLOAT : encodingForBits(bits));
                        }
                        mono[target++] = (float) (sum / channels);
                    }
                    remaining -= count;
                }
            }
            return new Decoded(mono, rate);
        }
    }

    private static int encodingForBits(int bits) {
        switch (bits) {
            case 8: return AudioFormat.ENCODING_PCM_8BIT;
            case 16: return AudioFormat.ENCODING_PCM_16BIT;
            case 24: return AudioFormat.ENCODING_PCM_24BIT_PACKED;
            case 32: return AudioFormat.ENCODING_PCM_32BIT;
            default: throw new IllegalArgumentException("Unsupported PCM depth");
        }
    }

    private static Decoded decodeMedia(File file, AtomicBoolean cancelled) throws IOException {
        MediaExtractor extractor = new MediaExtractor();
        MediaCodec codec = null;
        boolean started = false;
        try {
            extractor.setDataSource(file.getAbsolutePath());
            MediaFormat inputFormat = null;
            String mime = null;
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat candidate = extractor.getTrackFormat(i);
                String candidateMime = candidate.getString(MediaFormat.KEY_MIME);
                if (candidateMime != null && candidateMime.startsWith("audio/")) {
                    inputFormat = candidate;
                    mime = candidateMime;
                    extractor.selectTrack(i);
                    break;
                }
            }
            if (inputFormat == null) throw new IOException("파일에서 오디오 트랙을 찾지 못했습니다.");
            if (inputFormat.containsKey(MediaFormat.KEY_DURATION)
                    && inputFormat.getLong(MediaFormat.KEY_DURATION) > MAX_SECONDS * 1_000_000L) {
                throw new IOException("참조 음성은 30초 이하여야 합니다. 문장 전체가 들어간 짧은 파일을 선택해 주세요.");
            }
            int rate = integer(inputFormat, MediaFormat.KEY_SAMPLE_RATE, 0);
            int channels = integer(inputFormat, MediaFormat.KEY_CHANNEL_COUNT, 0);
            int encoding = AudioFormat.ENCODING_PCM_16BIT;
            inputFormat.setInteger(MediaFormat.KEY_PCM_ENCODING, encoding);
            codec = MediaCodec.createDecoderByType(mime);
            codec.configure(inputFormat, null, null, 0);
            codec.start();
            started = true;
            FloatBuffer decoded = new FloatBuffer();
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inputEnded = false, outputEnded = false;
            long lastProgress = System.nanoTime();
            while (!outputEnded) {
                checkCancelled(cancelled);
                boolean madeProgress = false;
                if (!inputEnded) {
                    int index = codec.dequeueInputBuffer(10_000);
                    if (index >= 0) {
                        ByteBuffer input = codec.getInputBuffer(index);
                        if (input == null) throw new IOException("오디오 디코더 입력 버퍼가 없습니다.");
                        input.clear();
                        int count = extractor.readSampleData(input, 0);
                        if (count < 0) {
                            codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputEnded = true;
                        } else {
                            if ((extractor.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_ENCRYPTED) != 0) {
                                throw new IOException("보호된 오디오 파일은 가져올 수 없습니다.");
                            }
                            codec.queueInputBuffer(index, 0, count, Math.max(0, extractor.getSampleTime()), 0);
                            extractor.advance();
                        }
                        madeProgress = true;
                    }
                }
                int outputIndex = codec.dequeueOutputBuffer(info, 10_000);
                if (outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat format = codec.getOutputFormat();
                    int nextRate = integer(format, MediaFormat.KEY_SAMPLE_RATE, rate);
                    int nextChannels = integer(format, MediaFormat.KEY_CHANNEL_COUNT, channels);
                    int nextEncoding = integer(format, MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT);
                    if (decoded.size > 0 && (nextRate != rate || nextChannels != channels || nextEncoding != encoding)) {
                        throw new IOException("파일 중간에 오디오 형식이 바뀌는 녹음은 지원하지 않습니다.");
                    }
                    rate = nextRate;
                    channels = nextChannels;
                    encoding = nextEncoding;
                    validateFormat(rate, channels);
                    madeProgress = true;
                } else if (outputIndex >= 0) {
                    try {
                        if (info.size > 0 && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                            validateFormat(rate, channels);
                            ByteBuffer output = codec.getOutputBuffer(outputIndex);
                            if (output == null || info.offset < 0 || info.size > output.capacity() - info.offset) {
                                throw new IOException("오디오 디코더 출력 버퍼가 올바르지 않습니다.");
                            }
                            int frameBytes = bytesPerSample(encoding) * channels;
                            if (info.size % frameBytes != 0) throw new IOException("디코딩된 음성 프레임이 잘렸습니다.");
                            int frames = info.size / frameBytes;
                            if ((long) decoded.size + frames > (long) rate * MAX_SECONDS) {
                                throw new IOException("참조 음성은 30초 이하여야 합니다.");
                            }
                            ByteBuffer pcm = output.duplicate().order(ByteOrder.LITTLE_ENDIAN);
                            pcm.position(info.offset);
                            pcm.limit(info.offset + info.size);
                            decoded.ensure(decoded.size + frames);
                            for (int i = 0; i < frames; i++) {
                                double sum = 0;
                                for (int channel = 0; channel < channels; channel++) sum += readSample(pcm, encoding);
                                decoded.values[decoded.size++] = (float) (sum / channels);
                            }
                        }
                        outputEnded = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                    } finally {
                        codec.releaseOutputBuffer(outputIndex, false);
                    }
                    madeProgress = true;
                }
                if (madeProgress) lastProgress = System.nanoTime();
                else if (System.nanoTime() - lastProgress > 15_000_000_000L) {
                    throw new IOException("음성 파일 디코딩이 응답하지 않습니다. PCM WAV로 다시 시도해 주세요.");
                }
            }
            validateFormat(rate, channels);
            return new Decoded(Arrays.copyOf(decoded.values, decoded.size), rate);
        } catch (IOException error) {
            throw error;
        } catch (RuntimeException error) {
            throw new IOException("이 음성 파일을 디코딩하지 못했습니다. WAV 또는 M4A로 다시 시도해 주세요.", error);
        } finally {
            if (codec != null) {
                if (started) try { codec.stop(); } catch (RuntimeException ignored) { }
                try { codec.release(); } catch (RuntimeException ignored) { }
            }
            extractor.release();
        }
    }

    private static int integer(MediaFormat format, String key, int fallback) {
        return format.containsKey(key) ? format.getInteger(key) : fallback;
    }

    private static void validateFormat(int rate, int channels) throws IOException {
        if (rate < 8_000 || rate > MAX_RATE) throw new IOException("지원하는 샘플레이트는 8–192 kHz입니다.");
        if (channels < 1 || channels > MAX_CHANNELS) throw new IOException("지원하는 오디오 채널 수는 1–8개입니다.");
    }

    private static int bytesPerSample(int encoding) throws IOException {
        switch (encoding) {
            case AudioFormat.ENCODING_PCM_8BIT: return 1;
            case AudioFormat.ENCODING_PCM_16BIT: return 2;
            case AudioFormat.ENCODING_PCM_24BIT_PACKED: return 3;
            case AudioFormat.ENCODING_PCM_32BIT:
            case AudioFormat.ENCODING_PCM_FLOAT: return 4;
            default: throw new IOException("이 PCM 오디오 형식은 지원하지 않습니다.");
        }
    }

    private static float readSample(ByteBuffer pcm, int encoding) throws IOException {
        switch (encoding) {
            case AudioFormat.ENCODING_PCM_8BIT: return ((pcm.get() & 255) - 128) / 128f;
            case AudioFormat.ENCODING_PCM_16BIT: return pcm.getShort() / 32768f;
            case AudioFormat.ENCODING_PCM_24BIT_PACKED: {
                int value = (pcm.get() & 255) | ((pcm.get() & 255) << 8) | (pcm.get() << 16);
                return value / 8388608f;
            }
            case AudioFormat.ENCODING_PCM_32BIT: return (float) (pcm.getInt() / 2147483648.0);
            case AudioFormat.ENCODING_PCM_FLOAT: {
                float value = pcm.getFloat();
                if (!Float.isFinite(value)) throw new IOException("음성 파일에 유효하지 않은 부동소수점 샘플이 있습니다.");
                return Math.max(-1f, Math.min(1f, value));
            }
            default: throw new IOException("지원하지 않는 PCM 인코딩입니다.");
        }
    }

    /** Windowed-sinc resampling. Anti-alias filtering avoids folding high frequencies into speech. */
    public static float[] resampleMono(float[] input, int sourceRate, AtomicBoolean cancelled) throws IOException {
        validateFormat(sourceRate, 1);
        checkCancelled(cancelled);
        if (input.length > (long) sourceRate * MAX_SECONDS) throw new IOException("참조 음성은 30초 이하여야 합니다.");
        if (sourceRate == SAMPLE_RATE) return input;
        int length = (int) Math.round(input.length * (double) SAMPLE_RATE / sourceRate);
        if (length == 0) return new float[0];
        double ratio = sourceRate / (double) SAMPLE_RATE;
        double cutoff = Math.min(1.0, 1.0 / ratio) * 0.94;
        int radius = (int) Math.ceil(16 * Math.max(1.0, ratio));
        int taps = radius * 2;
        int phases = 256;
        float[][] coefficients = new float[phases][taps];
        for (int phase = 0; phase < phases; phase++) {
            double fraction = phase / (double) phases;
            double weightSum = 0;
            for (int tap = 0; tap < taps; tap++) {
                double distance = tap - radius + 1 - fraction;
                double x = Math.PI * distance * cutoff;
                double sinc = Math.abs(x) < 1e-12 ? 1.0 : Math.sin(x) / x;
                double normalized = distance / radius;
                double window = Math.abs(normalized) >= 1 ? 0
                        : 0.42 + 0.5 * Math.cos(Math.PI * normalized) + 0.08 * Math.cos(2 * Math.PI * normalized);
                double weight = cutoff * sinc * window;
                coefficients[phase][tap] = (float) weight;
                weightSum += weight;
            }
            for (int tap = 0; tap < taps; tap++) coefficients[phase][tap] /= weightSum;
        }
        float[] output = new float[length];
        for (int i = 0; i < length; i++) {
            if ((i & 4095) == 0) checkCancelled(cancelled);
            double position = i * ratio;
            int center = (int) position;
            int phase = Math.min(phases - 1, (int) ((position - center) * phases));
            float[] weights = coefficients[phase];
            double sum = 0;
            for (int tap = 0; tap < taps; tap++) {
                int source = Math.max(0, Math.min(input.length - 1, center - radius + 1 + tap));
                sum += input[source] * weights[tap];
            }
            output[i] = (float) Math.max(-1.0, Math.min(1.0, sum));
        }
        return output;
    }

    private static int uint16(RandomAccessFile input) throws IOException {
        return input.readUnsignedByte() | input.readUnsignedByte() << 8;
    }

    private static long uint32(RandomAccessFile input) throws IOException {
        return (long) input.readUnsignedByte() | (long) input.readUnsignedByte() << 8
                | (long) input.readUnsignedByte() << 16 | (long) input.readUnsignedByte() << 24;
    }

    private static void checkCancelled(AtomicBoolean cancelled) throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted() || cancelled != null && cancelled.get()) {
            throw new InterruptedIOException("작업을 취소했습니다.");
        }
    }

    private static final class FloatBuffer {
        float[] values = new float[24_000];
        int size;
        void ensure(int required) {
            if (required > values.length) values = Arrays.copyOf(values, Math.max(required, values.length * 2));
        }
    }
}
