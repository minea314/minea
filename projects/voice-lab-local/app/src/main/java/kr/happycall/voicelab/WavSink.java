package kr.happycall.voicelab;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;

/** A small, streaming mono 24 kHz PCM16 WAVE writer. No audio leaves the device. */
public final class WavSink implements AutoCloseable {
    public static final int SAMPLE_RATE = 24_000;
    private static final long MAX_DATA_BYTES = 0xffff_ffffL - 36L;
    private final RandomAccessFile file;
    private final byte[] bytes = new byte[16_384];
    private long samples;
    private boolean closed;

    public WavSink(File destination) throws IOException {
        File parent = destination.getAbsoluteFile().getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            throw new IOException("음성 저장 폴더를 만들 수 없습니다.");
        }
        file = new RandomAccessFile(destination, "rw");
        try {
            file.setLength(0);
            writeHeader(0);
        } catch (IOException error) {
            try { file.close(); } catch (IOException ignored) { }
            throw error;
        }
    }

    public synchronized void write(float[] pcm) throws IOException {
        if (closed) throw new IOException("음성 파일이 이미 닫혔습니다.");
        if (pcm == null) throw new IllegalArgumentException("pcm == null");
        if ((samples + pcm.length) * 2L > MAX_DATA_BYTES) {
            throw new IOException("WAV 파일의 최대 크기를 초과했습니다.");
        }
        // Validate the whole chunk before writing any of it.
        for (float value : pcm) {
            if (!Float.isFinite(value)) throw new IOException("합성 음성에 유효하지 않은 샘플이 있습니다.");
        }
        int position = 0;
        while (position < pcm.length) {
            int count = Math.min(bytes.length / 2, pcm.length - position);
            for (int i = 0; i < count; i++) {
                float value = Math.max(-1f, Math.min(1f, pcm[position + i]));
                int quantized = Math.round(value * (value < 0f ? 32768f : 32767f));
                bytes[i * 2] = (byte) quantized;
                bytes[i * 2 + 1] = (byte) (quantized >>> 8);
            }
            file.write(bytes, 0, count * 2);
            samples += count;
            position += count;
        }
    }

    public synchronized double durationSeconds() {
        return samples / (double) SAMPLE_RATE;
    }

    @Override public synchronized void close() throws IOException {
        if (closed) return;
        closed = true;
        IOException failure = null;
        try {
            writeHeader(samples * 2L);
            file.getFD().sync();
        } catch (IOException error) {
            failure = error;
        } finally {
            try { file.close(); } catch (IOException error) {
                if (failure == null) failure = error;
                else failure.addSuppressed(error);
            }
        }
        if (failure != null) throw failure;
    }

    private void writeHeader(long dataBytes) throws IOException {
        file.seek(0);
        file.writeBytes("RIFF");
        put32(36L + dataBytes);
        file.writeBytes("WAVEfmt ");
        put32(16);
        put16(1); // Linear PCM.
        put16(1);
        put32(SAMPLE_RATE);
        put32(SAMPLE_RATE * 2L);
        put16(2);
        put16(16);
        file.writeBytes("data");
        put32(dataBytes);
    }

    private void put16(int value) throws IOException {
        file.write(value & 255);
        file.write((value >>> 8) & 255);
    }

    private void put32(long value) throws IOException {
        for (int shift = 0; shift < 32; shift += 8) file.write((int) (value >>> shift) & 255);
    }
}
