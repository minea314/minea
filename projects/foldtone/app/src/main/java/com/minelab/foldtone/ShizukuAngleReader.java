package com.minelab.foldtone;

import android.content.ComponentName;
import android.content.Context;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.RemoteException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;
import rikka.shizuku.Shizuku;

/** Foreground client for the official, explicitly authorized Shizuku UserService. */
public final class ShizukuAngleReader {
    public interface Listener {
        void onAngle(double angle, String source);
        void onStateChanged();
    }

    private static final int SERVICE_VERSION = 1301;
    private static final AtomicInteger REQUEST_CODES = new AtomicInteger(54100);
    private static final AtomicInteger READER_IDS = new AtomicInteger();
    private static final class Snapshot {
        final boolean running, hasAngle;
        final double angle;
        final String source, status;
        final long count;
        Snapshot(boolean running, boolean hasAngle, double angle, String source, String status, long count) {
            this.running = running; this.hasAngle = hasAngle; this.angle = angle;
            this.source = source; this.status = status; this.count = count;
        }
    }
    private static final class Session {
        final long generation;
        final Binder clientLife = new Binder();
        volatile boolean active = true;
        boolean binding, cleaned, polling;
        volatile boolean permissionPending;
        volatile int permissionCode = -1;
        volatile IBinder remote;
        IBinder.DeathRecipient remoteDeath;
        Shizuku.UserServiceArgs args;
        ServiceConnection connection;
        Runnable connectionTimeout;
        Session(long generation) { this.generation = generation; }
    }

    private final Context context;
    private final Listener listener;
    private final String readerTag;
    private final Object lock = new Object();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor(new ThreadFactory() {
        @Override public Thread newThread(Runnable work) {
            Thread thread = new Thread(work, "FoldTone-ShizukuClient");
            thread.setDaemon(true);
            return thread;
        }
    });
    private volatile Snapshot snapshot = empty("Shizuku 연결 대기");
    private volatile boolean binderReady, permissionGranted, disposed;
    private volatile int backendUid = -1;
    private Session session;
    private long generation, deliveredCount;
    private boolean callbackQueued;

    private final Shizuku.OnBinderReceivedListener binderReceived = new Shizuku.OnBinderReceivedListener() {
        @Override public void onBinderReceived() {
            work(new Runnable() {
                @Override public void run() {
                    if (disposed) return;
                    refreshBackend();
                    Session current;
                    synchronized (lock) { current = session; }
                    if (current != null && current.active) connect(current, false);
                    else publishIdle(binderReady ? "Shizuku 실행 중 · 연결 허용을 눌러주세요" : "Shizuku를 먼저 시작하세요");
                }
            });
        }
    };
    private final Shizuku.OnBinderDeadListener binderDead = new Shizuku.OnBinderDeadListener() {
        @Override public void onBinderDead() {
            binderReady = false;
            permissionGranted = false;
            backendUid = -1;
            invalidateCurrent("Shizuku 연결이 끊겼어요 · 다시 시작한 뒤 연결하세요");
        }
    };
    private final Shizuku.OnRequestPermissionResultListener permissionResult = new Shizuku.OnRequestPermissionResultListener() {
        @Override public void onRequestPermissionResult(final int requestCode, final int grantResult) {
            if (disposed) return;
            work(new Runnable() {
                @Override public void run() {
                    Session current;
                    synchronized (lock) { current = session; }
                    if (current == null || !current.active || current.permissionCode != requestCode) return;
                    permissionGranted = grantResult == PackageManager.PERMISSION_GRANTED;
                    current.permissionPending = false;
                    if (grantResult == PackageManager.PERMISSION_GRANTED) connect(current, false);
                    else publish(current, empty("Shizuku 권한을 허용하지 않았어요 · Shizuku 앱에서 권한을 확인하세요"));
                }
            });
        }
    };

    public ShizukuAngleReader(Context context, Listener listener) {
        Context app = context.getApplicationContext();
        this.context = app == null ? context : app;
        if (listener == null) throw new IllegalArgumentException("listener");
        this.listener = listener;
        readerTag = "foldtone-hinge-" + this.context.getApplicationInfo().uid + "-"
            + android.os.Process.myPid() + "-" + READER_IDS.incrementAndGet();
        Shizuku.addBinderReceivedListenerSticky(binderReceived, main);
        Shizuku.addBinderDeadListener(binderDead, main);
        Shizuku.addRequestPermissionResultListener(permissionResult, main);
    }

    /** Connects only with an already-authorized, running Shizuku backend. */
    public void start() { begin(false); }

    /** Call only from the user's explicit connect/allow action. */
    public void requestPermissionAndStart() { begin(true); }

    private void begin(final boolean askPermission) {
        final Session current;
        synchronized (lock) {
            if (disposed) return;
            if (session == null || !session.active) {
                generation++;
                session = new Session(generation);
                deliveredCount = 0;
                callbackQueued = false;
                snapshot = empty("Shizuku 상태 확인 중");
                queueCallbackLocked(generation);
            }
            current = session;
        }
        work(new Runnable() { @Override public void run() { connect(current, askPermission); } });
    }

    public void stop() { invalidateCurrent("Shizuku 각도 읽기 중지"); }

    public void dispose() {
        if (disposed) return;
        stop();
        disposed = true;
        Shizuku.removeBinderReceivedListener(binderReceived);
        Shizuku.removeBinderDeadListener(binderDead);
        Shizuku.removeRequestPermissionResultListener(permissionResult);
        io.shutdown(); // Already-queued cleanup completes; no lifecycle callback can restart it.
    }

    // All UI getters are cached and never perform Binder IPC.
    public boolean isRunning() { return snapshot.running; }
    public boolean hasAngle() { return snapshot.hasAngle; }
    public double getAngle() { return snapshot.angle; }
    public String getSource() { return snapshot.source; }
    public String getStatus() { return snapshot.status; }
    public long getReadingCount() { return snapshot.count; }
    public boolean getPermissionGranted() { return permissionGranted; }
    public boolean isShizukuRunning() { return binderReady; }
    public int getBackendUid() { return backendUid; }

    private void refreshBackend() {
        try {
            binderReady = Shizuku.pingBinder();
            if (!binderReady) { permissionGranted = false; backendUid = -1; return; }
            backendUid = Shizuku.getUid();
            permissionGranted = !Shizuku.isPreV11() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
        } catch (RuntimeException ignored) {
            binderReady = false; permissionGranted = false; backendUid = -1;
        }
    }

    private void connect(final Session current, boolean askPermission) {
        if (!isCurrent(current) || current.binding || current.polling) return;
        try {
            refreshBackend();
            if (!isCurrent(current)) return;
            if (!binderReady) {
                publish(current, empty("Shizuku가 실행되지 않았어요 · Shizuku 앱에서 시작하세요"));
                return;
            }
            if (Shizuku.isPreV11() || Shizuku.getVersion() < 13) {
                publish(current, empty("Shizuku 13 이상이 필요해요 · Shizuku 앱을 업데이트하세요"));
                return;
            }
            if (!permissionGranted) {
                if (!askPermission) {
                    if (!current.permissionPending) publish(current, empty("Shizuku 권한이 없어요 · 연결 허용을 눌러주세요"));
                    return;
                }
                if (current.permissionPending) return;
                if (Shizuku.shouldShowRequestPermissionRationale()) {
                    publish(current, empty("Shizuku 권한이 거절되어 있어요 · Shizuku 앱에서 폴드톤을 허용하세요"));
                    return;
                }
                current.permissionPending = true;
                current.permissionCode = REQUEST_CODES.incrementAndGet();
                publish(current, empty("Shizuku 확인창에서 폴드톤 연결을 허용하세요"));
                final int requestedCode = current.permissionCode;
                // The permission UI call shares the Activity lifecycle's main
                // thread so onStop cannot race a queued permission prompt.
                main.post(new Runnable() {
                    @Override public void run() {
                        if (!isCurrent(current) || !current.permissionPending || current.permissionCode != requestedCode) return;
                        try { Shizuku.requestPermission(requestedCode); }
                        catch (SecurityException ignored) {
                            permissionGranted = false;
                            fail(current, "Shizuku 권한 요청이 거절됐어요 · Shizuku 앱에서 확인하세요");
                        } catch (RuntimeException ignored) {
                            fail(current, "Shizuku 권한 확인창을 열 수 없어요 · 다시 연결하세요");
                        }
                    }
                });
                return;
            }
            // Check SDK authorization; the backend also enforces access when binding.
            permissionGranted = Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
            if (!permissionGranted) { publish(current, empty("Shizuku 권한이 해제됐어요 · 다시 허용하세요")); return; }
            current.args = new Shizuku.UserServiceArgs(new ComponentName(context, FoldAngleUserService.class))
                // The SDK caches local connections by tag. Isolating sessions
                // prevents an old death/callback from stopping a quick reconnect.
                .daemon(false).tag(readerTag + "-" + current.generation)
                .processNameSuffix("hinge_reader").debuggable(false).version(SERVICE_VERSION);
            current.connection = new ServiceConnection() {
                @Override public void onServiceConnected(ComponentName name, final IBinder service) {
                    work(new Runnable() { @Override public void run() { useService(current, service); } });
                }
                @Override public void onServiceDisconnected(ComponentName name) {
                    fail(current, "Shizuku 각도 서비스 연결이 끊겼어요 · 다시 연결하세요");
                }
            };
            current.binding = true;
            publish(current, empty("Shizuku 각도 서비스에 연결 중"));
            if (!isCurrent(current)) { cleanup(current); return; }
            current.connectionTimeout = new Runnable() {
                @Override public void run() {
                    if (isCurrent(current) && current.remote == null)
                        fail(current, "Shizuku 서비스 응답이 없어요 · Shizuku를 확인한 뒤 다시 연결하세요");
                }
            };
            main.postDelayed(current.connectionTimeout, 12000);
            Shizuku.bindUserService(current.args, current.connection);
        } catch (SecurityException ignored) {
            permissionGranted = false;
            fail(current, "Shizuku 연결 권한이 없어요 · Shizuku 앱에서 폴드톤을 허용하세요");
        } catch (RuntimeException ignored) {
            fail(current, "Shizuku 연결에 실패했어요 · Shizuku를 확인한 뒤 다시 연결하세요");
        }
    }

    private void useService(final Session current, IBinder remote) {
        if (!isCurrent(current)) {
            // The old session has its own tag and cannot address the new helper.
            if (!current.cleaned) cleanup(current);
            final boolean onlyOldService;
            synchronized (lock) {
                onlyOldService = session == null || session.remote != remote;
            }
            if (onlyOldService) FoldAngleProtocol.stop(remote);
            return;
        }
        if (current.polling) return;
        if (current.connectionTimeout != null) main.removeCallbacks(current.connectionTimeout);
        current.remote = remote;
        current.remoteDeath = new IBinder.DeathRecipient() {
            @Override public void binderDied() { fail(current, "Shizuku 각도 서비스가 종료됐어요 · 다시 연결하세요"); }
        };
        current.polling = true;
        try {
            remote.linkToDeath(current.remoteDeath, 0);
            FoldAngleProtocol.start(remote, current.clientLife);
            long previousCount = -1;
            while (isCurrent(current)) {
                FoldAngleState value = FoldAngleProtocol.read(remote); // Also renews the short helper lease.
                if (!isCurrent(current)) break;
                if (value.count < previousCount) throw new RemoteException("hinge state moved backwards");
                previousCount = value.count;
                String status = value.status == FoldAngleState.RECEIVING ? "Shizuku 접힘 각도 수신 중"
                    : value.status == FoldAngleState.NO_DATA ? "각도 로그 미수신 · 휴대폰을 천천히 접어보세요. 기기별 지원이 달라요"
                    : value.status == FoldAngleState.WAITING ? "Shizuku 연결됨 · 접힘 각도 로그를 기다리는 중"
                    : "Shizuku 각도 읽기가 종료됐어요 · 다시 연결하세요";
                publish(current, new Snapshot(value.running, value.hasAngle, value.angle, value.sourceName(), status, value.count));
                if (!value.running) { fail(current, status); break; }
                Thread.sleep(40);
            }
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
            fail(current, "Shizuku 각도 읽기가 중단됐어요 · 다시 연결하세요");
        } catch (RemoteException | RuntimeException ignored) {
            fail(current, "Shizuku 각도 서비스에 연결할 수 없어요 · 다시 연결하세요");
        } finally {
            cleanup(current);
        }
    }

    private boolean isCurrent(Session candidate) {
        synchronized (lock) { return !disposed && candidate.active && session == candidate && generation == candidate.generation; }
    }

    private void publish(Session current, Snapshot value) {
        synchronized (lock) {
            if (!isCurrent(current)) return;
            Snapshot old = snapshot;
            if (old.running == value.running && old.hasAngle == value.hasAngle && old.count == value.count
                && old.status.equals(value.status)) return;
            snapshot = value;
            queueCallbackLocked(current.generation);
        }
    }

    private void publishIdle(String status) {
        synchronized (lock) {
            if (disposed || session != null) return;
            snapshot = empty(status);
            queueCallbackLocked(generation);
        }
    }

    private void fail(Session current, String status) {
        synchronized (lock) {
            if (!isCurrent(current)) return;
            current.active = false;
            session = null;
            generation++;
            deliveredCount = 0;
            callbackQueued = false;
            snapshot = empty(status);
            queueCallbackLocked(generation);
        }
        work(new Runnable() { @Override public void run() { cleanup(current); } });
    }

    private void invalidateCurrent(String status) {
        final Session old;
        synchronized (lock) {
            old = session;
            session = null;
            if (old != null) old.active = false;
            generation++;
            deliveredCount = 0;
            callbackQueued = false;
            snapshot = empty(status);
            queueCallbackLocked(generation);
        }
        if (old != null) work(new Runnable() { @Override public void run() { cleanup(old); } });
    }

    /** Runs only on the serial I/O executor, before any subsequent bind request. */
    private void cleanup(Session old) {
        if (old.cleaned) return;
        old.cleaned = true;
        if (old.connectionTimeout != null) main.removeCallbacks(old.connectionTimeout);
        FoldAngleProtocol.stop(old.remote);
        if (old.remote != null && old.remoteDeath != null) {
            try { old.remote.unlinkToDeath(old.remoteDeath, 0); } catch (RuntimeException ignored) { }
        }
        if (old.binding && old.args != null) {
            try { Shizuku.unbindUserService(old.args, old.connection, true); } catch (RuntimeException ignored) { }
            // A cancelled bind may never receive a binder-death callback. Also
            // detach the SDK's local connection record for this unique tag.
            try { Shizuku.unbindUserService(old.args, old.connection, false); } catch (RuntimeException ignored) { }
        }
    }

    private void work(Runnable task) {
        try { io.execute(task); } catch (RejectedExecutionException ignored) { }
    }

    private void queueCallbackLocked(final long expectedGeneration) {
        if (callbackQueued || disposed) return;
        callbackQueued = true;
        main.post(new Runnable() {
            @Override public void run() {
                final Snapshot state;
                final boolean changedAngle;
                synchronized (lock) {
                    if (disposed || generation != expectedGeneration) return;
                    callbackQueued = false;
                    state = snapshot;
                    changedAngle = state.hasAngle && state.count > deliveredCount;
                    if (changedAngle) deliveredCount = state.count;
                }
                if (changedAngle) listener.onAngle(state.angle, state.source);
                synchronized (lock) { if (disposed || generation != expectedGeneration) return; }
                listener.onStateChanged();
            }
        });
    }

    private static Snapshot empty(String status) { return new Snapshot(false, false, Double.NaN, "", status, 0); }
}
