package com.minelab.foldtone;

import android.content.Context;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Process;
import android.os.RemoteException;
import android.os.SystemClock;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Official Shizuku UserService, not an Android Service. The user-selected
 * Shizuku backend supplies this process identity; no permissions are granted
 * or escalated by this class. Only two parsed hinge record types leave it.
 */
public final class FoldAngleUserService extends Binder {
    private static final long LEASE_MS = 4000;
    private final Object lock = new Object();
    private final int ownerUid;
    private final AtomicBoolean exiting = new AtomicBoolean();
    private volatile FoldAngleState state = FoldAngleState.empty(FoldAngleState.STOPPED, 0);
    private volatile long leaseDeadline = SystemClock.elapsedRealtime() + 10000;
    private volatile java.lang.Process child;
    private volatile boolean reading;
    private long startedAt;
    private IBinder clientLife;
    private final IBinder.DeathRecipient clientDeath = new IBinder.DeathRecipient() {
        @Override public void binderDied() { exitService(); }
    };

    /** Kept for framework construction; an older backend fails closed. */
    public FoldAngleUserService() { this(null); }

    /** Shizuku 13+ supplies the application's package Context. */
    public FoldAngleUserService(Context context) {
        ownerUid = context == null ? -1 : context.getApplicationInfo().uid;
        attachInterface(null, FoldAngleProtocol.DESCRIPTOR);
        Thread watchdog = new Thread(new Runnable() {
            @Override public void run() {
                try {
                    while (!exiting.get()) {
                        if (SystemClock.elapsedRealtime() > leaseDeadline) { exitService(); return; }
                        Thread.sleep(250);
                    }
                } catch (InterruptedException ignored) { exitService(); }
            }
        }, "FoldTone-HingeLease");
        watchdog.setDaemon(true);
        watchdog.start();
    }

    @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
        if (code == INTERFACE_TRANSACTION) {
            if (reply != null) reply.writeString(FoldAngleProtocol.DESCRIPTOR);
            return true;
        }
        int caller = Binder.getCallingUid();
        if (code == FoldAngleProtocol.SHIZUKU_DESTROY) {
            if (caller != ownerUid && caller != Process.myUid() && caller != 0) throw new SecurityException("caller");
            exitService(); // Official destroy is one-way; never wait for a reply.
            return true;
        }
        data.enforceInterface(FoldAngleProtocol.DESCRIPTOR);
        if (ownerUid < 0 || caller != ownerUid) throw new SecurityException("caller");
        if (exiting.get()) throw new IllegalStateException("stopping");
        switch (code) {
            case FoldAngleProtocol.START:
                IBinder life = data.readStrongBinder();
                noExtraData(data);
                if (life == null) throw new IllegalArgumentException("client life");
                startReader(life);
                if (reply != null) { reply.writeNoException(); reply.writeInt(FoldAngleProtocol.VERSION); }
                return true;
            case FoldAngleProtocol.READ:
                noExtraData(data);
                synchronized (lock) {
                    if (clientLife == null || !clientLife.isBinderAlive()) throw new IllegalStateException("client gone");
                    leaseDeadline = SystemClock.elapsedRealtime() + LEASE_MS;
                }
                FoldAngleState current = state;
                if (current.running && !current.hasAngle && SystemClock.elapsedRealtime() - startedAt >= 7000)
                    current = FoldAngleState.empty(FoldAngleState.NO_DATA, 0);
                if (reply != null) FoldAngleProtocol.writeState(reply, current);
                return true;
            case FoldAngleProtocol.STOP:
                noExtraData(data);
                exitService();
                return true;
            default:
                return super.onTransact(code, data, reply, flags);
        }
    }

    private void startReader(IBinder life) throws RemoteException {
        // Root is supported only if that is already the explicitly authorized
        // Shizuku backend. An adb-started backend runs this process as shell.
        if (Process.myUid() != 2000 && Process.myUid() != 0) throw new SecurityException("unsupported backend");
        synchronized (lock) {
            if (clientLife != null && clientLife != life) throw new IllegalStateException("existing client");
            if (reading) return;
            life.linkToDeath(clientDeath, 0);
            clientLife = life;
            leaseDeadline = SystemClock.elapsedRealtime() + LEASE_MS;
            startedAt = SystemClock.elapsedRealtime();
            state = FoldAngleState.empty(FoldAngleState.WAITING, 0);
            reading = true;
        }
        Thread reader = new Thread(new Runnable() {
            @Override public void run() { readAngles(); }
        }, "FoldTone-ShellHinge");
        reader.setDaemon(true);
        reader.start();
    }

    private void readAngles() {
        java.lang.Process process = null;
        long lastBootNs = 0;
        try {
            synchronized (lock) {
                if (!reading || exiting.get()) return;
                // Teardown takes this same lock before capturing child, so an
                // in-flight spawn can never be left behind by service exit.
                process = new ProcessBuilder("/system/bin/logcat", "-b", "main", "-v", "epoch", "-T", "1", "-s", "sensors-hal:I", "*:S")
                    .redirectErrorStream(true).start();
                child = process;
            }
            if (!reading || exiting.get()) return;
            try (BufferedReader input = new BufferedReader(new InputStreamReader(process.getInputStream(), "UTF-8"))) {
                while (reading && !exiting.get()) {
                    String line = input.readLine(); // Transient only; never logged, stored or sent over Binder.
                    if (line == null) break;
                    SamsungAngleParser.Reading sample = SamsungAngleParser.parse(
                        line, System.currentTimeMillis(), SystemClock.elapsedRealtimeNanos(), lastBootNs);
                    if (sample == null) continue;
                    lastBootNs = sample.bootTimestampNs;
                    synchronized (lock) {
                        if (!reading || exiting.get()) break;
                        int source = "folding_angle".equals(sample.source) ? FoldAngleState.SOURCE_FOLDING : FoldAngleState.SOURCE_LID;
                        state = new FoldAngleState(true, true, sample.angle, source, FoldAngleState.RECEIVING, state.count + 1);
                    }
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // Keep exception and raw device text out of the app-facing protocol.
        } finally {
            synchronized (lock) {
                reading = false;
                state = FoldAngleState.empty(exiting.get() ? FoldAngleState.STOPPED : FoldAngleState.ERROR, state.count);
            }
            closeProcess(process);
            if (child == process) child = null;
        }
    }

    private void exitService() {
        if (!exiting.compareAndSet(false, true)) return;
        reading = false;
        synchronized (lock) {
            state = FoldAngleState.empty(FoldAngleState.STOPPED, state.count);
            if (clientLife != null) {
                try { clientLife.unlinkToDeath(clientDeath, 0); } catch (RuntimeException ignored) { }
                clientLife = null;
            }
        }
        Thread cleanup = new Thread(new Runnable() {
            @Override public void run() {
                closeProcess(child);
                System.exit(0);
            }
        }, "FoldTone-HingeExit");
        cleanup.start();
    }

    private static void noExtraData(Parcel data) {
        if (data.dataAvail() != 0) throw new IllegalArgumentException("unexpected data");
    }

    private static void closeProcess(java.lang.Process process) {
        if (process == null) return;
        try { process.destroy(); } catch (RuntimeException ignored) { }
        try {
            if (!process.waitFor(200, TimeUnit.MILLISECONDS)) process.destroyForcibly();
        } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
        catch (RuntimeException ignored) { }
        try { process.getInputStream().close(); } catch (IOException | RuntimeException ignored) { }
        try { process.getErrorStream().close(); } catch (IOException | RuntimeException ignored) { }
        try { process.getOutputStream().close(); } catch (IOException | RuntimeException ignored) { }
    }
}
