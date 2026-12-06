package kr.happycall.voicelab;

import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;

import java.io.File;
import java.io.IOException;

/** Foreground-only reference recording. The caller obtains RECORD_AUDIO permission. */
public final class LocalRecorder implements AutoCloseable {
    public static final int MAX_SECONDS = 6;
    private static final int RATE = WavSink.SAMPLE_RATE;

    public interface Callback {
        void onProgress(double seconds);
        void onCompleted(File wav, double seconds);
        void onError(String message);
    }

    private static final class Session {
        final int generation;
        final File destination;
        final Callback callback;
        volatile boolean stopping;
        volatile boolean cancelled;
        volatile AudioRecord recorder;

        Session(int generation, File destination, Callback callback) {
            this.generation = generation;
            this.destination = destination;
            this.callback = callback;
        }
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Object lock = new Object();
    private Session active;
    private int generation;

    public void start(File destination, Callback callback) {
        if (destination == null || callback == null) throw new IllegalArgumentException("녹음 파일과 콜백이 필요합니다.");
        final Session session;
        synchronized (lock) {
            if (active != null) throw new IllegalStateException("이미 녹음 중입니다.");
            session = new Session(++generation, destination, callback);
            active = session;
        }
        new Thread(() -> record(session), "voice-reference-recorder").start();
    }

    /** Finish and keep the captured reference (at least one second is required). */
    public void stop() {
        Session session;
        synchronized (lock) { session = active; }
        if (session != null) requestStop(session, false);
    }

    /** Stop, discard the partial file, and suppress completion/error callbacks. */
    public void cancel() {
        Session session;
        synchronized (lock) {
            session = active;
            // Also invalidate a completion already queued on the main thread.
            generation++;
            if (session != null) session.cancelled = true;
        }
        if (session != null) requestStop(session, true);
    }

    public boolean isRecording() {
        synchronized (lock) { return active != null; }
    }

    @Override public void close() { cancel(); }

    private void requestStop(Session session, boolean cancel) {
        if (cancel) session.cancelled = true;
        session.stopping = true;
        AudioRecord recorder = session.recorder;
        // stop() wakes a blocked read. The worker remains the sole owner of release().
        if (recorder != null) {
            try { recorder.stop(); } catch (IllegalStateException ignored) { }
        }
    }

    private void record(Session session) {
        WavSink sink = null;
        AudioRecord recorder = null;
        String failure = null;
        double seconds = 0;
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO);
            int minimum = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT);
            if (minimum <= 0) throw new IOException("이 기기에서 24 kHz 마이크 녹음을 시작할 수 없습니다.");
            recorder = new AudioRecord(MediaRecorder.AudioSource.MIC, RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                    Math.max(minimum, RATE / 5 * 2));
            if (recorder.getState() != AudioRecord.STATE_INITIALIZED) {
                throw new IOException("마이크를 초기화할 수 없습니다. 다른 녹음 앱을 종료하고 다시 시도해 주세요.");
            }
            session.recorder = recorder;
            sink = new WavSink(session.destination);
            if (!session.stopping) recorder.startRecording();
            if (!session.stopping && recorder.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                throw new IOException("마이크가 녹음 상태로 전환되지 않았습니다.");
            }
            short[] input = new short[RATE / 10];
            int written = 0;
            int lastProgress = -RATE;
            while (!session.stopping && written < RATE * MAX_SECONDS) {
                int count = recorder.read(input, 0, Math.min(input.length, RATE * MAX_SECONDS - written),
                        AudioRecord.READ_BLOCKING);
                if (count < 0) {
                    if (session.stopping) break;
                    throw new IOException("마이크 입력이 중단되었습니다 (" + count + ").");
                }
                if (count == 0) continue;
                if (session.cancelled) break;
                float[] pcm = new float[count];
                for (int i = 0; i < count; i++) pcm[i] = input[i] / 32768f;
                sink.write(pcm);
                written += count;
                if (written - lastProgress >= RATE / 5) {
                    lastProgress = written;
                    postProgress(session, written / (double) RATE);
                }
            }
            seconds = sink.durationSeconds();
            if (!session.cancelled && seconds < 1.0) {
                throw new IOException("녹음이 너무 짧습니다. 안내 문장을 1초 이상 읽어 주세요.");
            }
        } catch (SecurityException error) {
            failure = "마이크 권한이 필요합니다. 앱의 마이크 권한을 허용해 주세요.";
        } catch (Exception error) {
            failure = error.getMessage() != null ? error.getMessage() : "음성을 녹음하지 못했습니다.";
        } finally {
            session.recorder = null;
            if (recorder != null) {
                try { recorder.stop(); } catch (IllegalStateException ignored) { }
                try { recorder.release(); } catch (RuntimeException ignored) { }
            }
            if (sink != null) {
                try { sink.close(); } catch (IOException error) {
                    if (failure == null) failure = "녹음 파일을 저장하지 못했습니다: " + error.getMessage();
                }
            }
            if (session.cancelled || failure != null) session.destination.delete();
            synchronized (lock) {
                if (active == session) active = null;
            }
        }
        final String message = failure;
        final double duration = seconds;
        main.post(() -> {
            if (!isCurrent(session)) return;
            if (message != null) session.callback.onError(message);
            else session.callback.onCompleted(session.destination, duration);
        });
    }

    private void postProgress(Session session, double seconds) {
        main.post(() -> {
            if (isCurrent(session) && !session.stopping) session.callback.onProgress(seconds);
        });
    }

    private boolean isCurrent(Session session) {
        synchronized (lock) {
            return !session.cancelled && generation == session.generation;
        }
    }
}
