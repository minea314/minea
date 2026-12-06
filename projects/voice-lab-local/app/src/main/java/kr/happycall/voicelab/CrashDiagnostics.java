package kr.happycall.voicelab;

import android.app.ActivityManager;
import android.app.Application;
import android.app.ApplicationExitInfo;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.os.Build;
import android.os.Debug;
import android.os.Process;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Properties;

/**
 * Bounded app-private crash evidence. No audio, transcript, entered text, exception messages,
 * native tombstone contents or device identifiers are collected.
 *
 * Construct on any thread, then call initialize/begin/stage/handled/finish on the serial
 * worker. report() and previousFailureSummary() only read a cached String, so UI copy is cheap.
 * Stage/outcome arguments must be internal labels; never pass a user's input.
 * Java handlers cannot intercept a native SIGILL/SIGSEGV or a system kill: Android exit
 * history supplies those records on the next process start, when available.
 */
public final class CrashDiagnostics {
    private static final int MAX_JOURNAL_BYTES = 64 * 1024;
    private static final int MAX_EVENTS_CHARS = 10_000;
    private static final long HISTORY_WINDOW_MS = 14L * 24 * 60 * 60 * 1000;
    private static State shared;
    private final State state;

    private static final class State {
        final Context app;
        final ActivityManager manager;
        final File journal;
        final String processName;
        final long processStarted = System.currentTimeMillis();
        final StringBuilder events = new StringBuilder();
        boolean initialized;
        boolean active;
        String operation = "idle";
        String stage = "startup";
        String outcome = "";
        String memory = "";
        String exception = "";
        String priorCheckpoint = "";
        String exitHistory = "아직 Android 종료 기록을 확인하지 않았습니다.";
        String persistenceStatus = "";
        String version = "unknown";
        long operationStarted;
        long checkpointAt;
        long seenExitTimestamp;
        long lastSystemSummaryAt;
        volatile String priorFailure = "";
        volatile String cachedReport = "진단 정보를 준비하는 중입니다.";
        byte[] emergencyReserve = new byte[16 * 1024];

        State(Context context) {
            Context application = context.getApplicationContext();
            app = application == null ? context : application;
            manager = app.getSystemService(ActivityManager.class);
            processName = Application.getProcessName();
            journal = new File(app.getFilesDir(), "voice-lab-diagnostics.properties");
        }
    }

    public CrashDiagnostics(Context context) {
        if (context == null) throw new IllegalArgumentException("context");
        synchronized (CrashDiagnostics.class) {
            if (shared == null) {
                shared = new State(context);
                final State installed = shared;
                final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
                Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
                    installed.emergencyReserve = null;
                    try {
                        synchronized (installed) {
                            installed.exception = stackLocations(error);
                            installed.stage = "uncaught_java_exception";
                            installed.checkpointAt = System.currentTimeMillis();
                            addEvent(installed, "UNCAUGHT " + error.getClass().getName());
                            persist(installed);
                        }
                    } catch (Throwable ignored) {
                        // Recording must never replace Android's original crash handling.
                    } finally {
                        if (previous != null) previous.uncaughtException(thread, error);
                        else {
                            Process.killProcess(Process.myPid());
                            System.exit(10);
                        }
                    }
                });
            }
            state = shared;
        }
    }

    /** Disk and binder work: invoke once on the app's serial worker before model operations. */
    private void initializeUnsafe() {
        synchronized (state) {
            if (state.initialized) return;
            state.initialized = true;
            try {
                PackageInfo info = state.app.getPackageManager().getPackageInfo(state.app.getPackageName(), 0);
                state.version = info.versionName + " (" + info.getLongVersionCode() + ")";
            } catch (Exception ignored) { }
            Properties previous = readJournal(state.journal);
            state.seenExitTimestamp = positiveLong(previous.getProperty("seen_exit_timestamp"));
            if (!previous.isEmpty()) state.priorCheckpoint = priorCheckpoint(previous);
            readExitHistory(state);
            if (state.priorFailure.isEmpty() && "true".equals(previous.getProperty("active"))) {
                state.priorFailure = "이전 실행의 작업 완료 기록이 없습니다. 마지막 단계: "
                        + bounded(previous.getProperty("stage", "확인 불가"), 100)
                        + ". 종료 원인은 아직 확인되지 않았습니다.";
            }
            addEvent(state, "START process=" + state.processName);
            checkpoint(state);
        }
    }

    private void beginUnsafe(String internalOperation) {
        initialize();
        synchronized (state) {
            state.active = true;
            state.operation = bounded(internalOperation, 120);
            state.stage = "begin";
            state.outcome = "";
            state.exception = "";
            state.operationStarted = System.currentTimeMillis();
            addEvent(state, "BEGIN " + state.operation);
            checkpoint(state);
        }
    }

    /** Persists this checkpoint before returning, suitable immediately before a native run. */
    private void stageUnsafe(String internalStage) {
        initialize();
        synchronized (state) {
            state.stage = bounded(internalStage, 180);
            addEvent(state, "STAGE " + state.stage);
            checkpoint(state);
        }
    }

    private void handledUnsafe(Throwable error) {
        if (error == null) return;
        initialize();
        synchronized (state) {
            state.exception = stackLocations(error);
            addEvent(state, "HANDLED " + error.getClass().getName());
            checkpoint(state);
        }
    }

    private void finishUnsafe(String internalOutcome) {
        initialize();
        synchronized (state) {
            state.active = false;
            state.outcome = bounded(internalOutcome, 180);
            addEvent(state, "END " + state.outcome);
            checkpoint(state);
        }
    }

    // A diagnostic failure must never turn a handled engine error into an app crash.
    public void initialize() {
        try { initializeUnsafe(); } catch (Throwable ignored) { noteDiagnosticFailure(); }
    }
    public void begin(String internalOperation) {
        try { beginUnsafe(internalOperation); } catch (Throwable ignored) { noteDiagnosticFailure(); }
    }
    public void stage(String internalStage) {
        try { stageUnsafe(internalStage); } catch (Throwable ignored) { noteDiagnosticFailure(); }
    }
    public void handled(Throwable error) {
        try { handledUnsafe(error); } catch (Throwable ignored) { noteDiagnosticFailure(); }
    }
    public void finish(String internalOutcome) {
        try { finishUnsafe(internalOutcome); } catch (Throwable ignored) { noteDiagnosticFailure(); }
    }
    private void noteDiagnosticFailure() {
        state.persistenceStatus = "진단 수집 일부를 완료하지 못했습니다.";
    }

    public String report() { return state.cachedReport; }
    public String previousFailureSummary() {
        String failure = state.priorFailure;
        return failure.isEmpty()
                ? "새로 확인된 비정상 종료 기록은 없습니다. 종료 기록이 없으면 원인을 단정할 수 없습니다."
                : failure;
    }

    private static void checkpoint(State state) {
        state.checkpointAt = System.currentTimeMillis();
        state.memory = memorySnapshot(state);
        persist(state);
        // Android retains a short summary in ApplicationExitInfo even after a native crash.
        // It is supplementary to the disk journal and intentionally excludes user content.
        if (state.manager != null && state.checkpointAt - state.lastSystemSummaryAt >= 1000) {
            try {
                state.manager.setProcessStateSummary(utf8Prefix("VL|" + state.operation + "|" + state.stage, 128));
                state.lastSystemSummaryAt = state.checkpointAt;
            } catch (RuntimeException ignored) { }
        }
        updateReport(state);
    }

    private static String memorySnapshot(State state) {
        Runtime runtime = Runtime.getRuntime();
        StringBuilder result = new StringBuilder();
        result.append("java_used_MiB=").append(mib(runtime.totalMemory() - runtime.freeMemory()))
                .append(" java_limit_MiB=").append(mib(runtime.maxMemory()));
        try {
            result.append(" native_allocated_MiB=").append(mib(Debug.getNativeHeapAllocatedSize()));
            Debug.MemoryInfo process = new Debug.MemoryInfo();
            Debug.getMemoryInfo(process);
            result.append(" sampled_process_pss_MiB=").append(mib(process.getTotalPss() * 1024L));
        } catch (RuntimeException ignored) { result.append(" process_memory=unavailable"); }
        if (state.manager != null) try {
            ActivityManager.MemoryInfo system = new ActivityManager.MemoryInfo();
            state.manager.getMemoryInfo(system);
            result.append(" system_available_MiB=").append(mib(system.availMem))
                    .append(" system_total_MiB=").append(mib(system.totalMem))
                    .append(" system_low_memory=").append(system.lowMemory);
        } catch (RuntimeException ignored) { result.append(" system_memory=unavailable"); }
        return result.toString();
    }

    private static void readExitHistory(State state) {
        if (state.manager == null) { state.exitHistory = "Android 종료 기록 서비스를 사용할 수 없습니다."; return; }
        try {
            List<ApplicationExitInfo> history = state.manager.getHistoricalProcessExitReasons(state.app.getPackageName(), 0, 16);
            StringBuilder report = new StringBuilder();
            report.append("low_memory_kill_reporting=").append(ActivityManager.isLowMemoryKillReportSupported()).append('\n');
            long cutoff = state.processStarted - HISTORY_WINDOW_MS;
            long priorSeen = state.seenExitTimestamp;
            int included = 0;
            for (ApplicationExitInfo exit : history) {
                String processName = exit.getProcessName();
                String packageName = state.app.getPackageName();
                if (!processName.equals(packageName) && !processName.startsWith(packageName + ":")) continue;
                long time = exit.getTimestamp();
                if (time < cutoff || time > state.processStarted) continue;
                state.seenExitTimestamp = Math.max(state.seenExitTimestamp, time);
                int reason = exit.getReason(), status = exit.getStatus();
                report.append(formatTime(time)).append(" process=").append(processName)
                        .append(" pid=").append(exit.getPid())
                        .append(" reason=").append(reasonName(reason)).append('(').append(reason).append(')')
                        .append(" status=").append(status);
                if (reason == ApplicationExitInfo.REASON_SIGNALED || reason == ApplicationExitInfo.REASON_CRASH_NATIVE)
                    report.append(" signal=").append(signalName(status));
                report.append(" sampled_pss_KiB=").append(exit.getPss())
                        .append(" sampled_rss_KiB=").append(exit.getRss())
                        .append(" importance=").append(exit.getImportance()).append('\n');
                String description = exit.getDescription();
                if (description != null && !description.isEmpty()) report.append("  system_description=").append(bounded(description, 600)).append('\n');
                byte[] savedSummary = exit.getProcessStateSummary();
                if (savedSummary != null && savedSummary.length > 0)
                    report.append("  last_process_state=").append(bounded(new String(savedSummary, StandardCharsets.UTF_8), 200)).append('\n');
                if (state.priorFailure.isEmpty() && time > priorSeen && noteworthy(reason)) {
                    state.priorFailure = "최근 비정상 종료 기록 (" + formatTime(time) + "): " + reasonSummary(reason, status);
                }
                if (++included >= 8) break;
            }
            if (included == 0) report.append("최근 14일 내에 보존된 이 앱의 종료 기록이 없습니다. 기록이 없다는 사실만으로 정상 종료라고 단정할 수 없습니다.\n");
            report.append("PSS/RSS는 Android가 마지막으로 표본 수집한 값이며, 종료 직전 최대 메모리가 아닙니다. 0은 표본이 없을 수도 있습니다.\n");
            state.exitHistory = report.toString();
        } catch (RuntimeException unavailable) {
            state.exitHistory = "Android 종료 기록을 읽지 못했습니다: " + unavailable.getClass().getName();
        }
    }

    static boolean noteworthy(int reason) {
        return reason == ApplicationExitInfo.REASON_CRASH || reason == ApplicationExitInfo.REASON_CRASH_NATIVE
                || reason == ApplicationExitInfo.REASON_LOW_MEMORY || reason == ApplicationExitInfo.REASON_ANR
                || reason == ApplicationExitInfo.REASON_SIGNALED || reason == ApplicationExitInfo.REASON_INITIALIZATION_FAILURE
                || reason == ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE;
    }

    static String reasonSummary(int reason, int status) {
        switch (reason) {
            case ApplicationExitInfo.REASON_CRASH_NATIVE:
                return "Android가 네이티브 오류 종료로 기록했습니다" + (status > 0 ? " (" + signalName(status) + ", " + status + ")" : "") + ". 메모리 부족 여부는 이 기록만으로 확정할 수 없습니다.";
            case ApplicationExitInfo.REASON_CRASH:
                return "Android가 Java 런타임 오류 종료로 기록했습니다. 진단 정보의 예외 종류와 마지막 단계를 확인해 주세요.";
            case ApplicationExitInfo.REASON_LOW_MEMORY:
                return "Android가 메모리 압박에 따른 시스템 종료로 기록했습니다.";
            case ApplicationExitInfo.REASON_ANR:
                return "Android가 응답 없음(ANR) 종료로 기록했습니다.";
            case ApplicationExitInfo.REASON_SIGNALED:
                return "종료 신호 " + signalName(status) + " (" + status + ")가 기록되었습니다. 신호만으로 메모리 부족이라고 단정할 수 없습니다.";
            case ApplicationExitInfo.REASON_INITIALIZATION_FAILURE:
                return "Android가 앱 초기화 실패 종료로 기록했습니다.";
            case ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE:
                return "Android가 과도한 자원 사용에 따른 종료로 기록했습니다. 상세 원인은 진단 정보를 확인해 주세요.";
            case ApplicationExitInfo.REASON_PACKAGE_UPDATED:
                return "앱 업데이트로 인한 종료 기록입니다.";
            case ApplicationExitInfo.REASON_USER_REQUESTED:
                return "사용자 또는 앱 상태 변경 요청에 따른 종료 기록입니다.";
            default:
                return "종료 이유 " + reasonName(reason) + "가 기록되었습니다.";
        }
    }

    static String reasonName(int reason) {
        switch (reason) {
            case 0: return "UNKNOWN"; case 1: return "EXIT_SELF"; case 2: return "SIGNALED";
            case 3: return "LOW_MEMORY"; case 4: return "CRASH_JAVA"; case 5: return "CRASH_NATIVE";
            case 6: return "ANR"; case 7: return "INITIALIZATION_FAILURE"; case 8: return "PERMISSION_CHANGE";
            case 9: return "EXCESSIVE_RESOURCE_USAGE"; case 10: return "USER_REQUESTED"; case 11: return "USER_STOPPED";
            case 12: return "DEPENDENCY_DIED"; case 13: return "OTHER"; case 14: return "FREEZER";
            case 15: return "PACKAGE_STATE_CHANGE"; case 16: return "PACKAGE_UPDATED";
            default: return "UNRECOGNIZED_" + reason;
        }
    }

    static String signalName(int signal) {
        switch (signal) {
            case 4: return "SIGILL"; case 6: return "SIGABRT"; case 7: return "SIGBUS";
            case 9: return "SIGKILL"; case 11: return "SIGSEGV"; case 15: return "SIGTERM";
            default: return signal == 0 ? "not_reported" : "signal_" + signal;
        }
    }

    static String stackLocations(Throwable error) {
        StringBuilder result = new StringBuilder();
        Throwable current = error;
        for (int cause = 0; current != null && cause < 4; cause++) {
            // Exception messages can embed an entered sentence or a filename. Do not copy them.
            result.append(cause == 0 ? "" : "caused_by ").append(current.getClass().getName()).append('\n');
            StackTraceElement[] stack = current.getStackTrace();
            for (int i = 0; i < Math.min(16, stack.length); i++) result.append("  at ").append(stack[i].getClassName())
                    .append('.').append(stack[i].getMethodName()).append(':').append(stack[i].getLineNumber()).append('\n');
            Throwable next = current.getCause();
            if (next == current) break;
            current = next;
        }
        return bounded(result.toString(), 5000);
    }

    private static void addEvent(State state, String event) {
        state.events.append(formatTime(System.currentTimeMillis())).append(' ').append(bounded(event, 250)).append('\n');
        if (state.events.length() > MAX_EVENTS_CHARS) state.events.delete(0, state.events.length() - MAX_EVENTS_CHARS);
    }

    private static void persist(State state) {
        File temporary = new File(state.journal.getParentFile(), state.journal.getName() + ".tmp");
        try {
            Properties values = new Properties();
            values.setProperty("format", "voice-lab-diagnostics-v1");
            values.setProperty("process", state.processName);
            values.setProperty("pid", Integer.toString(Process.myPid()));
            values.setProperty("session_started", Long.toString(state.processStarted));
            values.setProperty("checkpoint_at", Long.toString(state.checkpointAt));
            values.setProperty("operation_started", Long.toString(state.operationStarted));
            values.setProperty("active", Boolean.toString(state.active));
            values.setProperty("operation", state.operation);
            values.setProperty("stage", state.stage);
            values.setProperty("outcome", state.outcome);
            values.setProperty("memory", state.memory);
            values.setProperty("exception_locations", state.exception);
            values.setProperty("events", state.events.toString());
            values.setProperty("seen_exit_timestamp", Long.toString(state.seenExitTimestamp));
            ByteArrayOutputStream data = new ByteArrayOutputStream();
            try (OutputStreamWriter writer = new OutputStreamWriter(data, StandardCharsets.UTF_8)) { values.store(writer, "Local diagnostic metadata only; no user text or audio"); }
            byte[] bytes = data.toByteArray();
            if (bytes.length > MAX_JOURNAL_BYTES) throw new java.io.IOException("diagnostic_limit");
            try (FileOutputStream output = new FileOutputStream(temporary)) { output.write(bytes); output.getFD().sync(); }
            Files.move(temporary.toPath(), state.journal.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            state.persistenceStatus = "진단 체크포인트 저장됨";
        } catch (Exception failure) {
            state.persistenceStatus = "진단 파일 저장 실패: " + failure.getClass().getSimpleName();
            temporary.delete();
        }
    }

    private static Properties readJournal(File file) {
        Properties result = new Properties();
        try {
            if (!file.isFile() || file.length() > MAX_JOURNAL_BYTES) return result;
            try (FileInputStream input = new FileInputStream(file);
                 InputStreamReader reader = new InputStreamReader(input, StandardCharsets.UTF_8)) { result.load(reader); }
        } catch (Exception ignored) { result.clear(); }
        return result;
    }

    private static String priorCheckpoint(Properties previous) {
        StringBuilder result = new StringBuilder();
        String[] fields = {"process", "pid", "session_started", "checkpoint_at", "active", "operation", "stage", "outcome", "memory", "exception_locations", "events"};
        for (String field : fields) if (previous.containsKey(field))
            result.append(field).append('=').append(bounded(previous.getProperty(field), 5000)).append('\n');
        return bounded(result.toString(), 12_000);
    }

    private static void updateReport(State state) {
        state.cachedReport = "내 목소리 실험실 · 로컬 진단\n"
                + "version=" + state.version + "\nmodel=" + Build.MODEL + " sdk=" + Build.VERSION.SDK_INT
                + " android=" + Build.VERSION.RELEASE + "\nsoc_model=" + Build.SOC_MODEL
                + " soc_manufacturer=" + Build.SOC_MANUFACTURER + " hardware=" + Build.HARDWARE
                + "\nconfigured_onnxruntime=1.24.3"
                + "\nabis=" + String.join(",", Build.SUPPORTED_ABIS) + "\nprocess=" + state.processName
                + "\n\n[이전 종료 요약]\n" + (state.priorFailure.isEmpty() ? "새로 확인된 비정상 종료 기록은 없습니다. 기록이 없으면 원인을 단정할 수 없습니다." : state.priorFailure)
                + "\n\n[Android 종료 기록]\n" + state.exitHistory
                + "\n[이전 실행의 마지막 체크포인트]\n" + (state.priorCheckpoint.isEmpty() ? "기록 없음 (0.1.0에는 저장 기능이 없었습니다.)\n" : state.priorCheckpoint)
                + "\n[현재 실행]\nactive=" + state.active + " operation=" + state.operation + " stage=" + state.stage
                + "\n" + state.memory + "\n" + state.persistenceStatus + "\n" + state.exception + state.events
                + "\n녹음·대본·입력 문장·예외 메시지는 이 진단에 기록하지 않습니다. 자동 전송 기능은 없습니다.\n";
    }

    static byte[] utf8Prefix(String text, int maxBytes) {
        String bounded = text;
        while (bounded.getBytes(StandardCharsets.UTF_8).length > maxBytes && !bounded.isEmpty())
            bounded = bounded.substring(0, bounded.offsetByCodePoints(bounded.length(), -1));
        return bounded.getBytes(StandardCharsets.UTF_8);
    }

    private static String bounded(String value, int max) {
        if (value == null) return "";
        String safe = value.replace('\0', ' ');
        return safe.length() <= max ? safe : safe.substring(0, max) + "…";
    }
    private static long positiveLong(String value) {
        try { return Math.max(0, Long.parseLong(value)); } catch (Exception ignored) { return 0; }
    }
    private static String mib(long bytes) { return String.format(Locale.ROOT, "%.1f", bytes / 1048576.0); }
    private static String formatTime(long epoch) { return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.KOREA).format(new Date(epoch)); }
}
