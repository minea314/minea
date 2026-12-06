package com.minelab.foldtone;

import android.app.Activity;
import android.app.Presentation;
import android.content.Context;
import android.graphics.drawable.ColorDrawable;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.Looper;
import android.view.Display;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import androidx.core.util.Consumer;
import androidx.window.area.WindowAreaCapability;
import androidx.window.area.WindowAreaController;
import androidx.window.area.WindowAreaInfo;
import androidx.window.area.WindowAreaPresentationSessionCallback;
import androidx.window.area.WindowAreaSessionPresenter;
import androidx.window.java.area.WindowAreaControllerCallbackAdapter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;

/**
 * Presents a passive musical readout without transferring the inner Activity.
 * All methods and callbacks run on the main thread. Call resume() in onResume,
 * pause() in onStop (not onPause, because a system consent dialog can pause us),
 * and dispose() in onDestroy. Only startDisplay() requests a new connection.
 */
public final class CoverDisplayController {
    public interface Listener { void onCoverDisplayStateChanged(); }

    // The vendor's close() is global, so ownership must survive Activity replacement.
    // These numeric leases contain no Activity reference and are main-thread confined.
    private static long nextAreaLease, areaLeaseOwner;
    private final Activity activity;
    private Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Executor executor;
    private final DisplayManager displayManager;
    private final ArrayList<Display> candidates = new ArrayList<>();
    private WindowAreaControllerCallbackAdapter areaController;
    private Consumer<List<WindowAreaInfo>> areaListener;
    private WindowAreaInfo rearArea;
    private WindowAreaCapability.Status capability =
        WindowAreaCapability.Status.WINDOW_AREA_STATUS_UNSUPPORTED;
    private Request request;
    private Presentation presentation;
    private CoverNoteView coverView;
    private Display[] displays = new Display[0];
    private int activityDisplayId = -1, rearAreaCount;
    private long observerGeneration, availabilitySerial;
    private boolean foreground, disposed, displayListenerRegistered, areaReceived, waitingForArea;
    private String areaError, displayError, lastError;
    private String status = "외부 화면 지원 정보를 확인하는 중이에요.";
    private String diagnostics = "외부 화면 상태를 아직 확인하지 않았어요.";
    private String note = "—", syllable = "각도 대기", scaleName = "음계 대기";
    private double frequency = Double.NaN, angle = Double.NaN;
    private boolean playing;
    private Runnable availabilityTimeout;

    public CoverDisplayController(Activity activity, Listener listener) {
        this.activity = activity;
        this.listener = listener;
        executor = activity.getMainExecutor();
        displayManager = (DisplayManager)activity.getSystemService(Context.DISPLAY_SERVICE);
    }

    /** Observes capabilities; this never requests consent or reconnects automatically. */
    public void resume() {
        if (disposed) return;
        if (foreground) { displaysChanged(); return; }
        foreground = true;
        areaReceived = false;
        rearArea = null;
        rearAreaCount = 0;
        areaError = null;
        capability = WindowAreaCapability.Status.WINDOW_AREA_STATUS_UNSUPPORTED;
        final long generation = ++observerGeneration;
        scanDisplays();
        if (displayManager != null) {
            try {
                displayManager.registerDisplayListener(displayListener, main);
                displayListenerRegistered = true;
            } catch (RuntimeException failure) { displayError = failure.getClass().getSimpleName(); }
        }
        try {
            if (areaController == null) areaController =
                new WindowAreaControllerCallbackAdapter(WindowAreaController.getOrCreate());
            areaListener = infos -> {
                if (disposed || !foreground || generation != observerGeneration) return;
                areaReceived = true;
                rearArea = null;
                rearAreaCount = 0;
                capability = WindowAreaCapability.Status.WINDOW_AREA_STATUS_UNSUPPORTED;
                for (WindowAreaInfo info : infos) {
                    if (!WindowAreaInfo.Type.TYPE_REAR_FACING.equals(info.getType())) continue;
                    rearAreaCount++;
                    WindowAreaCapability.Status next = info.getCapability(
                        WindowAreaCapability.Operation.OPERATION_PRESENT_ON_AREA).getStatus();
                    if (rearArea == null || priority(next) > priority(capability)) {
                        rearArea = info;
                        capability = next;
                    }
                }
                if (waitingForArea && available()) {
                    cancelAvailabilityWait();
                    attemptStart();
                } else {
                    if (!hasOperation()) status = idleStatus();
                    publish();
                }
            };
            areaController.addWindowAreaInfoListListener(executor, areaListener);
        } catch (RuntimeException failure) { areaFailed(failure); }
        catch (LinkageError failure) { areaFailed(failure); }
        if (!hasOperation()) status = idleStatus();
        publish();
    }

    /** Keeps a consent request alive across transient onPause; call this only in onStop. */
    public void pause() {
        foreground = false;
        observerGeneration++;
        removeAreaListener();
        if (displayManager != null && displayListenerRegistered) {
            try { displayManager.unregisterDisplayListener(displayListener); }
            catch (RuntimeException ignored) { }
        }
        displayListenerRegistered = false;
        stopDisplay();
    }

    /** Explicit user action. No display IDs or hidden device-state APIs are used. */
    public void startDisplay() {
        if (disposed) return;
        if (!foreground || activity.isFinishing() || activity.isDestroyed()) {
            status = "앱을 연 상태에서 외부 화면을 연결해 주세요.";
            publish();
            return;
        }
        if (hasOperation()) {
            if (request != null && request.cancelled) {
                status = "이전 연결 요청을 마무리하고 있어요. 시스템 창을 닫은 뒤 다시 연결해 주세요.";
                publish();
            }
            return;
        }
        lastError = null;
        scanDisplays();
        if (areaController != null && areaError == null && !areaReceived) {
            waitingForArea = true;
            status = "기기의 이중 화면 지원 정보를 확인하는 중이에요.";
            final long serial = ++availabilitySerial;
            availabilityTimeout = () -> {
                if (disposed || !foreground || !waitingForArea || serial != availabilitySerial) return;
                cancelAvailabilityWait();
                attemptStart();
            };
            main.postDelayed(availabilityTimeout, 2000);
            publish();
            return;
        }
        attemptStart();
    }

    public void stopDisplay() {
        cancelAvailabilityWait();
        coverView = null;
        if (request != null) {
            request.cancelled = true;
            request.closePresenter();
            status = "외부 화면 연결 요청을 마무리하는 중이에요.";
        } else status = "외부 화면 연결을 해제했어요.";
        dismissPresentation();
        publish();
    }

    public void dispose() {
        if (disposed) return;
        pause();
        disposed = true;
        listener = null;
    }

    public void update(String note, String syllable, double frequencyHz, double hingeAngleDeg,
                       String scaleName, boolean playing) {
        this.note = note;
        this.syllable = syllable;
        frequency = frequencyHz;
        angle = hingeAngleDeg;
        this.scaleName = scaleName;
        this.playing = playing;
        if (coverView != null) applyReading(coverView);
    }

    public boolean isRunning() {
        return presentation != null || (request != null && request.presenter != null && !request.cancelled);
    }

    public boolean isConnecting() { return waitingForArea || (request != null && !isRunning()); }
    public String getStatus() { return status; }
    public String getDiagnostics() { return diagnostics; }

    private void attemptStart() {
        if (disposed || !foreground || hasOperation()) return;
        scanDisplays();
        if (available() && rearArea != null && areaController != null) {
            if (areaLeaseOwner != 0) {
                status = "이전 화면 연결 요청을 마무리하고 있어요. 시스템 창을 닫은 뒤 다시 연결해 주세요.";
                publish();
                return;
            }
            // PRESENT is intentionally the only WindowArea operation used by this app.
            Request next = new Request(++nextAreaLease);
            areaLeaseOwner = next.serial;
            request = next;
            status = "커버 화면 연결을 요청했어요. 시스템 안내가 나오면 확인해 주세요.";
            publish();
            try {
                areaController.presentContentOnWindowArea(rearArea.getToken(), activity, executor, next);
            } catch (RuntimeException failure) { next.failBeforeStart(failure); }
            catch (LinkageError failure) { next.failBeforeStart(failure); }
            return;
        }
        if (!candidates.isEmpty()) { startPresentation(candidates.get(0)); return; }
        status = idleStatus();
        publish();
    }

    private void startPresentation(Display display) {
        Presentation next = null;
        try {
            next = new Presentation(activity, display, android.R.style.Theme_Material_NoActionBar_Fullscreen);
            next.requestWindowFeature(Window.FEATURE_NO_TITLE);
            next.setCancelable(false);
            next.setCanceledOnTouchOutside(false);
            makePassive(next.getWindow());
            CoverNoteView view = new CoverNoteView(next.getContext());
            next.setContentView(view);
            applyReading(view);
            final Presentation owned = next;
            next.setOnDismissListener(dialog -> {
                if (presentation != owned) return;
                presentation = null;
                coverView = null;
                status = "외부 화면 연결이 종료됐어요.";
                scanDisplays();
                publish();
            });
            presentation = next;
            coverView = view;
            next.show();
            if (presentation == next) status = "외부 화면에 음을 표시하고 있어요.";
        } catch (RuntimeException failure) {
            lastError = failure.getClass().getSimpleName();
            if (presentation == next) presentation = null;
            coverView = null;
            if (next != null) try { next.dismiss(); } catch (RuntimeException ignored) { }
            status = "외부 화면을 열 수 없어요. 화면 연결 상태를 확인해 주세요.";
        }
        publish();
    }

    private final class Request implements WindowAreaPresentationSessionCallback {
        final long serial;
        WindowAreaSessionPresenter presenter;
        boolean cancelled, ended, closeSent, visible;
        String failureStatus;

        Request(long serial) { this.serial = serial; }

        @Override public void onSessionStarted(WindowAreaSessionPresenter session) {
            // An ended callback no longer owns the component-global close operation.
            if (ended || request != this || areaLeaseOwner != serial) return;
            presenter = session;
            if (cancelled || disposed || !foreground) {
                cancelled = true;
                closePresenter();
                return;
            }
            try {
                // setContentView can make the panel visible; configure passive flags first.
                makePassive(session.getWindow());
                CoverNoteView view = new CoverNoteView(session.getContext());
                applyReading(view);
                coverView = view;
                status = "커버 화면이 연결됐어요. 화면 표시를 기다리고 있어요.";
                session.setContentView(view);
            } catch (RuntimeException failure) { failSession(failure); }
            catch (LinkageError failure) { failSession(failure); }
            publish();
        }

        @Override public void onContainerVisibilityChanged(boolean isVisible) {
            if (request != this || ended || cancelled || disposed || !foreground) return;
            visible = isVisible;
            status = isVisible ? "커버 화면에 음을 표시하고 있어요."
                : "커버 화면이 연결됐어요. 화면 표시를 기다리고 있어요.";
            publish();
        }

        @Override public void onSessionEnded(Throwable failure) {
            if (ended) return;
            ended = true;
            presenter = null;
            if (areaLeaseOwner == serial) areaLeaseOwner = 0;
            if (request != this) return;
            request = null;
            coverView = null;
            if (failure != null) lastError = failure.getClass().getSimpleName();
            if (failureStatus != null) status = failureStatus;
            else if (cancelled) status = "외부 화면 연결을 해제했어요.";
            else if (failure != null) status = "커버 화면 연결을 완료하지 못했어요. 기기 상태를 확인해 주세요.";
            else status = "커버 화면 연결이 종료됐어요.";
            scanDisplays();
            publish();
        }

        void failBeforeStart(Throwable failure) {
            if (presenter != null) { failSession(failure); return; }
            ended = true;
            if (areaLeaseOwner == serial) areaLeaseOwner = 0;
            if (request != this) return;
            request = null;
            lastError = failure.getClass().getSimpleName();
            status = "커버 화면 연결을 시작하지 못했어요. 잠시 후 다시 연결해 주세요.";
            publish();
        }

        void failSession(Throwable failure) {
            cancelled = true;
            coverView = null;
            lastError = failure.getClass().getSimpleName();
            failureStatus = "커버 화면에 읽기 전용 창을 만들 수 없어 연결을 종료했어요.";
            status = failureStatus;
            closePresenter();
        }

        void closePresenter() {
            if (presenter == null || closeSent || ended || areaLeaseOwner != serial) return;
            closeSent = true;
            try { presenter.close(); }
            catch (RuntimeException failure) { lastError = failure.getClass().getSimpleName(); }
            catch (LinkageError failure) { lastError = failure.getClass().getSimpleName(); }
        }
    }

    private static void makePassive(Window window) {
        if (window == null) throw new IllegalStateException("No presentation window");
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        window.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        window.setBackgroundDrawable(new ColorDrawable(0xff0c1020));
        window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
    }

    private final DisplayManager.DisplayListener displayListener = new DisplayManager.DisplayListener() {
        @Override public void onDisplayAdded(int displayId) { displaysChanged(); }
        @Override public void onDisplayChanged(int displayId) { displaysChanged(); }
        @Override public void onDisplayRemoved(int displayId) { displaysChanged(); }
    };

    private void displaysChanged() {
        if (disposed || !foreground) return;
        scanDisplays();
        if (presentation != null && !isCurrentCandidate(presentation.getDisplay())) {
            dismissPresentation();
            coverView = null;
            status = "연결했던 외부 화면을 더 이상 사용할 수 없어요.";
        } else if (!hasOperation()) status = idleStatus();
        publish();
    }

    private void scanDisplays() {
        candidates.clear();
        displays = new Display[0];
        activityDisplayId = -1;
        displayError = null;
        try {
            Display current = activity.getDisplay();
            if (current != null) activityDisplayId = current.getDisplayId();
            if (displayManager != null) {
                displays = displayManager.getDisplays();
                for (Display display : displayManager.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)) {
                    if (eligible(display)) candidates.add(display);
                }
            }
        } catch (RuntimeException failure) { displayError = failure.getClass().getSimpleName(); }
    }

    private boolean eligible(Display display) {
        if (display == null || !display.isValid() || activityDisplayId < 0
                || display.getDisplayId() == activityDisplayId || display.getState() != Display.STATE_ON) return false;
        int flags = display.getFlags();
        return (flags & Display.FLAG_PRESENTATION) != 0 && (flags & Display.FLAG_PRIVATE) == 0;
    }

    private boolean isCurrentCandidate(Display display) {
        if (!eligible(display)) return false;
        for (Display candidate : candidates) {
            if (candidate.getDisplayId() == display.getDisplayId()) return true;
        }
        return false;
    }

    private boolean available() {
        return WindowAreaCapability.Status.WINDOW_AREA_STATUS_AVAILABLE.equals(capability);
    }

    private boolean hasOperation() { return waitingForArea || request != null || presentation != null; }

    private String idleStatus() {
        if (areaLeaseOwner != 0 && (request == null || request.serial != areaLeaseOwner))
            return "이전 화면 연결 요청을 마무리하고 있어요. 시스템 창을 닫은 뒤 다시 연결해 주세요.";
        if (available()) return "커버 화면 동시 표시를 연결할 수 있어요.";
        if (!candidates.isEmpty()) return "연결할 수 있는 공개 외부 화면이 있어요.";
        if (WindowAreaCapability.Status.WINDOW_AREA_STATUS_UNAVAILABLE.equals(capability))
            return "커버 화면 동시 표시를 지금 사용할 수 없어요. 기기 상태를 바꾼 뒤 다시 확인해 주세요.";
        if (WindowAreaCapability.Status.WINDOW_AREA_STATUS_ACTIVE.equals(capability))
            return "이중 화면 기능이 이미 사용 중이에요. 기존 화면 모드를 종료한 뒤 연결해 주세요.";
        if (areaError != null || displayError != null)
            return "외부 화면 지원 정보를 읽지 못했어요. 화면 진단을 확인해 주세요.";
        if (!areaReceived) return "아직 이중 화면 지원 정보를 받지 못했어요. 잠시 후 다시 연결해 주세요.";
        return "현재 기기에서 커버 화면 동시 표시를 지원하지 않거나 연결 가능한 외부 화면이 없어요.";
    }

    private void areaFailed(Throwable failure) {
        areaError = failure.getClass().getSimpleName();
        removeAreaListener();
        areaController = null;
    }

    private void removeAreaListener() {
        if (areaController != null && areaListener != null) {
            try { areaController.removeWindowAreaInfoListListener(areaListener); }
            catch (RuntimeException ignored) { }
            catch (LinkageError ignored) { }
        }
        areaListener = null;
    }

    private void cancelAvailabilityWait() {
        waitingForArea = false;
        availabilitySerial++;
        if (availabilityTimeout != null) main.removeCallbacks(availabilityTimeout);
        availabilityTimeout = null;
    }

    private void dismissPresentation() {
        Presentation previous = presentation;
        presentation = null;
        if (previous != null) try { previous.dismiss(); } catch (RuntimeException ignored) { }
    }

    private void applyReading(CoverNoteView view) {
        view.update(note, syllable, frequency, angle, scaleName, playing);
    }

    private void publish() {
        StringBuilder text = new StringBuilder();
        text.append("WindowArea PRESENT: ").append(areaReceived ? capability.toString() : "아직 수신하지 않음")
            .append("\n후면 영역 수: ").append(rearAreaCount)
            .append("\n현재 앱 화면 ID: ").append(activityDisplayId)
            .append("\n공개 Presentation 대상: ").append(candidates.size())
            .append("\n연결 방식: ").append(presentation != null ? "Presentation"
                : request != null ? "WindowArea PRESENT" : "없음");
        if (areaLeaseOwner != 0) text.append("\n앱 전체 WindowArea 요청: ").append(areaLeaseOwner);
        if (request != null) text.append("\n요청: ").append(request.serial)
            .append(request.cancelled ? " · 취소 마무리 중" : request.visible ? " · 표시 중" : " · 표시 대기");
        if (areaError != null) text.append("\nWindowArea 오류: ").append(areaError);
        if (displayError != null) text.append("\nDisplayManager 오류: ").append(displayError);
        if (lastError != null) text.append("\n마지막 연결 오류: ").append(lastError);
        for (Display display : displays) {
            try {
                Display.Mode mode = display.getMode();
                text.append("\n화면 #").append(display.getDisplayId()).append(": ")
                    .append(safeName(display.getName())).append(" · ")
                    .append(mode.getPhysicalWidth()).append('×').append(mode.getPhysicalHeight())
                    .append(" · state=").append(display.getState())
                    .append(" · flags=0x").append(Integer.toHexString(display.getFlags()));
                if (display.getDisplayId() == activityDisplayId) text.append(" · 현재 앱 화면");
            } catch (RuntimeException ignored) { text.append("\n화면 정보 변경됨"); }
        }
        diagnostics = text.toString();
        if (!disposed && listener != null) listener.onCoverDisplayStateChanged();
    }

    private static int priority(WindowAreaCapability.Status value) {
        if (WindowAreaCapability.Status.WINDOW_AREA_STATUS_AVAILABLE.equals(value)) return 4;
        if (WindowAreaCapability.Status.WINDOW_AREA_STATUS_ACTIVE.equals(value)) return 3;
        if (WindowAreaCapability.Status.WINDOW_AREA_STATUS_UNAVAILABLE.equals(value)) return 2;
        return 1;
    }

    private static String safeName(String value) {
        if (value == null) return "이름 없음";
        String result = value.replace('\n', ' ').replace('\r', ' ');
        return result.length() <= 80 ? result : result.substring(0, 80);
    }
}
