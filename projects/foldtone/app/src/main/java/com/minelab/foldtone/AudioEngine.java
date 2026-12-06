package com.minelab.foldtone;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.Process;

/** A restartable, foreground-only AudioTrack renderer. The Activity owns audio focus. */
public final class AudioEngine {
    private static final class Parameters {
        final double baseMidi, bend;
        final float gain;
        final float transitionMs;
        final int timbre;
        final boolean gate;
        Parameters(double baseMidi, double bend, float gain, int timbre, boolean gate, float transitionMs) {
            this.baseMidi = baseMidi;
            this.bend = bend;
            this.gain = gain;
            this.transitionMs = transitionMs;
            this.timbre = timbre;
            this.gate = gate;
        }
    }

    private static final class Session {
        volatile boolean active = true;
        volatile boolean running;
        volatile AudioTrack track;
        Thread thread;
    }

    private final Object lock = new Object();
    private final AudioManager manager;
    private volatile Session session;
    private volatile Parameters parameters = new Parameters(69.0, 0.0, .65f, 0, false, 60f);
    private volatile String error;
    private volatile int sampleRate = 48000;

    public AudioEngine(Context context) {
        manager = (AudioManager) context.getApplicationContext().getSystemService(Context.AUDIO_SERVICE);
    }

    /** Initialization happens on the renderer thread so an audio route cannot block the UI. */
    public void start() {
        synchronized (lock) {
            if (session != null && session.active) return;
            Parameters p = parameters;
            parameters = new Parameters(p.baseMidi, p.bend, p.gain, p.timbre, false, p.transitionMs);
            error = null;
            final Session next = new Session();
            session = next;
            next.thread = new Thread(new Runnable() {
                @Override public void run() { render(next); }
            }, "FoldTone-Audio");
            next.thread.start();
        }
    }

    /** Silences and unblocks the current track. Its renderer releases it in finally. */
    public void stop() {
        final Session old;
        synchronized (lock) {
            Parameters p = parameters;
            parameters = new Parameters(p.baseMidi, p.bend, p.gain, p.timbre, false, p.transitionMs);
            old = session;
            session = null;
            if (old != null) old.active = false;
        }
        if (old != null) {
            old.running = false;
            AudioTrack track = old.track;
            if (track != null) {
                // pause/stop interrupts a blocking write made by another thread.
                try { track.pause(); } catch (RuntimeException ignored) { }
                try { track.flush(); } catch (RuntimeException ignored) { }
                try { track.stop(); } catch (RuntimeException ignored) { }
            }
            if (old.thread != null) old.thread.interrupt();
        }
    }

    public void setParameters(double frequencyHz, float gain, int timbre, boolean gate) {
        double midi = !Double.isNaN(frequencyHz) && !Double.isInfinite(frequencyHz) && frequencyHz > 0
            ? 69.0 + 12.0 * Math.log(frequencyHz / 440.0) / Math.log(2.0) : 69.0;
        setMusicalParameters(midi, 0.0, gain, timbre, gate, 3f);
    }

    public void setMusicalParameters(double baseMidi, double bendSemitones, float gain, int timbre,
            boolean gate, float transitionMs) {
        parameters = new Parameters(baseMidi, bendSemitones, gain, timbre, gate, transitionMs);
    }

    public int getSampleRate() { return sampleRate; }
    public boolean isRunning() {
        Session value = session;
        return value != null && value.active && value.running;
    }
    public String getError() { return error; }

    private void render(Session current) {
        AudioTrack track = null;
        try {
            try { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO); } catch (RuntimeException ignored) { }
            int rate = readProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE, 48000, 32000, 96000);
            int burst = readProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER, 192, 64, 1024);
            int minimum = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT);
            if (minimum <= 0) {
                rate = 48000;
                minimum = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT);
            }
            if (minimum <= 0) throw new IllegalStateException("PCM 오디오를 초기화할 수 없습니다 (" + minimum + ")");
            int bytes = Math.max(minimum, burst * 3 * 4);
            track = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(new AudioFormat.Builder()
                    .setSampleRate(rate)
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .setBufferSizeInBytes(bytes)
                .build();
            if (track.getState() != AudioTrack.STATE_INITIALIZED) throw new IllegalStateException("오디오 장치를 열 수 없습니다");
            current.track = track;
            if (!current.active) return;
            sampleRate = track.getSampleRate();
            // The platform may raise this request to the minimum its current route permits.
            track.setBufferSizeInFrames(burst * 2);
            SynthCore core = new SynthCore(sampleRate);
            float[] buffer = new float[burst];
            track.play();
            if (!current.active) return;
            current.running = true;
            int emptyWrites = 0;
            while (current.active) {
                Parameters p = parameters;
                core.setMusicalParameters(p.baseMidi, p.bend, p.gain, p.timbre, p.gate, p.transitionMs);
                core.render(buffer, 0, buffer.length);
                int offset = 0;
                while (offset < buffer.length && current.active) {
                    int written = track.write(buffer, offset, buffer.length - offset, AudioTrack.WRITE_BLOCKING);
                    if (!current.active) break;
                    if (written < 0) throw new IllegalStateException("오디오 출력 오류 (" + written + ")");
                    if (written == 0) {
                        if (++emptyWrites >= 12) throw new IllegalStateException("오디오 출력이 응답하지 않습니다");
                        Thread.sleep(2);
                    } else {
                        emptyWrites = 0;
                        offset += written;
                    }
                }
            }
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException exception) {
            if (current.active && session == current) {
                String message = exception.getMessage();
                error = message != null ? message : exception.getClass().getSimpleName();
            }
        } finally {
            current.active = false;
            current.running = false;
            if (track != null) {
                try { track.pause(); } catch (RuntimeException ignored) { }
                try { track.flush(); } catch (RuntimeException ignored) { }
                try { track.release(); } catch (RuntimeException ignored) { }
            }
            current.track = null;
        }
    }

    private int readProperty(String key, int fallback, int min, int max) {
        if (manager == null) return fallback;
        try {
            int value = Integer.parseInt(manager.getProperty(key));
            return value >= min && value <= max ? value : fallback;
        } catch (RuntimeException ignored) { return fallback; }
    }
}
