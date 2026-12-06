package com.minelab.foldtone;

import android.app.Activity;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.database.ContentObserver;
import android.hardware.SensorManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.Display;
import android.view.OrientationEventListener;
import android.view.Surface;

/** App-local portrait/180-degree requests; never changes system rotation settings. */
public final class PortraitOrientationController {
    private final Activity activity;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final PortraitRotationPolicy policy;
    private OrientationEventListener detector;
    private long detectorGeneration;
    private boolean active, observing, autoRotate, sensorAvailable, reverse;
    private int latestAngle = OrientationEventListener.ORIENTATION_UNKNOWN;
    private int basisDisplayId = -1, portraitSensorAngle;
    private boolean naturalLandscape, basisResolved, restoreReverseAfterBasis;
    private int basisRechecks;
    private String error = "";

    private final Runnable settle = () -> evaluateAngle();
    private final ContentObserver rotationSetting = new ContentObserver(main) {
        @Override public void onChange(boolean selfChange) {
            if (!active) return;
            readAutoRotate();
            policy.reset(reverse);
            main.removeCallbacks(settle);
            evaluateAngle();
        }
    };

    public PortraitOrientationController(Activity activity, boolean restoredReverse) {
        this.activity = activity;
        reverse = restoredReverse;
        policy = new PortraitRotationPolicy(reverse);
        // Capture the system's portrait baseline before our first explicit request.
        refreshDisplayBasis();
        if (basisResolved) requestPortrait(reverse);
        else {
            restoreReverseAfterBasis = reverse;
            requestPortrait(false);
        }
    }

    public void resume() {
        if (active) return;
        active = true;
        latestAngle = OrientationEventListener.ORIENTATION_UNKNOWN;
        policy.reset(reverse);
        refreshDisplayBasis();
        readAutoRotate();
        try {
            activity.getContentResolver().registerContentObserver(
                Settings.System.getUriFor(Settings.System.ACCELEROMETER_ROTATION), false, rotationSetting);
            observing = true;
        } catch (RuntimeException failure) { error = failure.getClass().getSimpleName(); }
        try {
            // A fresh listener resets Android's last-angle cache. Reusing one
            // after pause can suppress the first event for a stationary phone.
            final long generation = ++detectorGeneration;
            detector = new OrientationEventListener(activity, SensorManager.SENSOR_DELAY_UI) {
                @Override public void onOrientationChanged(int orientation) {
                    if (!active || generation != detectorGeneration) return;
                    latestAngle = orientation;
                    evaluateAngle();
                }
            };
            sensorAvailable = detector.canDetectOrientation();
            if (sensorAvailable) detector.enable();
        } catch (RuntimeException failure) {
            sensorAvailable = false;
            error = failure.getClass().getSimpleName();
        }
        requestPortrait(reverse);
    }

    public void pause() {
        active = false;
        main.removeCallbacks(settle);
        latestAngle = OrientationEventListener.ORIENTATION_UNKNOWN;
        policy.reset(reverse);
        detectorGeneration++;
        if (detector != null) {
            try { detector.disable(); }
            catch (RuntimeException failure) { error = failure.getClass().getSimpleName(); }
            detector = null;
        }
        if (observing) {
            try { activity.getContentResolver().unregisterContentObserver(rotationSetting); }
            catch (RuntimeException ignored) { }
        }
        observing = false;
    }

    public void configurationChanged() {
        refreshDisplayBasis();
        evaluateAngle();
        // Do not re-request on every configuration event: Android may choose a
        // compatibility window, and retry loops cannot make it respect a request.
    }

    public boolean isReverse() { return reverse; }

    private void readAutoRotate() {
        try {
            autoRotate = Settings.System.getInt(activity.getContentResolver(),
                Settings.System.ACCELEROMETER_ROTATION, 1) != 0;
        } catch (RuntimeException failure) {
            autoRotate = false;
            error = failure.getClass().getSimpleName();
        }
    }

    private void evaluateAngle() {
        main.removeCallbacks(settle);
        if (!active || activity.isFinishing() || activity.isDestroyed()) return;
        if (!basisResolved) {
            refreshDisplayBasis();
            if (!basisResolved) {
                if (basisRechecks++ < 8) main.postDelayed(settle, PortraitRotationPolicy.STABLE_MS);
                return;
            }
        }
        if (!autoRotate) return;
        int relative = latestAngle < 0 || latestAngle >= 360 ? -1
            : (latestAngle - portraitSensorAngle + 360) % 360;
        Boolean next = policy.update(relative, SystemClock.elapsedRealtime());
        if (next != null) requestPortrait(next.booleanValue());
        // OrientationEventListener emits only changed integer angles. This
        // recheck also completes the dwell for a perfectly stationary phone.
        if (policy.hasPending()) main.postDelayed(settle, PortraitRotationPolicy.STABLE_MS);
    }

    private void requestPortrait(boolean nextReverse) {
        int requested = nextReverse ? ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT
            : ActivityInfo.SCREEN_ORIENTATION_PORTRAIT;
        try {
            if (activity.getRequestedOrientation() != requested) activity.setRequestedOrientation(requested);
            reverse = nextReverse;
            policy.reset(reverse);
        } catch (RuntimeException failure) {
            error = failure.getClass().getSimpleName();
            policy.reset(reverse);
        }
    }

    private void refreshDisplayBasis() {
        try {
            Display display = activity.getDisplay();
            if (display == null) return;
            Display.Mode mode = display.getMode();
            boolean landscape = mode.getPhysicalWidth() > mode.getPhysicalHeight();
            boolean changed = basisDisplayId != display.getDisplayId() || naturalLandscape != landscape;
            if (!changed && basisResolved) return;
            if (changed) {
                basisDisplayId = display.getDisplayId();
                naturalLandscape = landscape;
                basisResolved = false;
                basisRechecks = 0;
                policy.reset(reverse);
                main.removeCallbacks(settle);
            }
            if (landscape) {
                // Natural-landscape devices differ in which odd rotation means
                // normal portrait. Do not freeze an unobserved OEM default.
                int observed = display.getRotation();
                if (activity.getResources().getConfiguration().orientation == Configuration.ORIENTATION_PORTRAIT
                    && (observed == Surface.ROTATION_90 || observed == Surface.ROTATION_270)) {
                    int upright = observed;
                    if (activity.getRequestedOrientation() == ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT)
                        upright = (upright + 2) % 4;
                    // OEL and Surface rotations have opposite signs.
                    portraitSensorAngle = (360 - upright * 90) % 360;
                    basisResolved = true;
                }
            } else {
                portraitSensorAngle = 0;
                basisResolved = true;
            }
            // Raw device posture remains valid while only the display basis
            // changes. Clearing it could starve a stationary OEL listener.
            if (basisResolved && restoreReverseAfterBasis) {
                restoreReverseAfterBasis = false;
                requestPortrait(true);
            }
        } catch (RuntimeException failure) { error = failure.getClass().getSimpleName(); }
    }

    public String getDiagnostics() {
        return "허용: 세로 / 거꾸로 세로만"
            + "\n시스템 자동 회전: " + autoRotate
            + "\n자세 센서 사용 가능: " + sensorAvailable
            + "\n현재 요청: " + (reverse ? "거꾸로 세로" : "세로")
            + "\n자세 각도: " + latestAngle
            + "\n세로 기준 각도: " + portraitSensorAngle
            + "\n화면 기준 확인: " + basisResolved
            + "\n동작 중: " + active
            + (error.isEmpty() ? "" : "\n회전 제어 정보: " + error);
    }
}
