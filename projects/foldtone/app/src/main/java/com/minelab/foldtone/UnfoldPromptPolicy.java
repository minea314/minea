package com.minelab.foldtone;

/**
 * One startup opportunity to ask for opening a physically closed foldable.
 *
 * The Activity owns the dialog and calls this policy on its main thread. Only
 * physical sensor readings qualify; a manual control value is never evidence
 * that the phone is folded. A brief permission Activity may pause the host, so
 * only resumed time counts toward the initial data timeout. A genuine stop or
 * a deliberate user dismissal consumes the opportunity for this launch.
 */
public final class UnfoldPromptPolicy {
    public static final double CLOSED_MAX_DEGREES = 10.0;
    public static final double OPEN_MIN_DEGREES = 30.0;
    public static final long DATA_WAIT_MS = 6000L;

    private enum State { WAITING_FOR_DATA, READY_TO_SHOW, SHOWING, FINISHED }

    private State state;
    private boolean resumed;
    private long lastResumedTickMs;
    private long waitedMs;

    /** Pass false for a disabled preference or an Activity restored from state. */
    public UnfoldPromptPolicy(boolean enabled) {
        state = enabled ? State.WAITING_FOR_DATA : State.FINISHED;
    }

    public void onResume(long nowMs) {
        if (resumed) {
            tick(nowMs);
            return;
        }
        resumed = true;
        lastResumedTickMs = nowMs;
    }

    public void onPause(long nowMs) {
        tick(nowMs);
        resumed = false;
    }

    /** Call for a real Activity stop, not for a transient permission pause. */
    public void onBackground() {
        resumed = false;
        state = State.FINISHED;
    }

    /**
     * Accepts hinge degrees from a physical sensor. The platform hinge type may
     * report up to 360 degrees, while Samsung's supported log formats use 180.
     * Opened past 30 degrees is sufficient; playing does not require flatness.
     */
    public void onAngle(double angle, boolean physical, long nowMs) {
        tick(nowMs);
        if (state == State.FINISHED || !physical || Double.isNaN(angle)
                || Double.isInfinite(angle) || angle < 0.0 || angle > 360.0) return;
        if (state == State.WAITING_FOR_DATA) {
            state = angle <= CLOSED_MAX_DEGREES ? State.READY_TO_SHOW : State.FINISHED;
        } else if (angle >= OPEN_MIN_DEGREES) {
            state = State.FINISHED;
        }
    }

    /** Use an elapsed/monotonic clock, e.g. SystemClock.elapsedRealtime(). */
    public void tick(long nowMs) {
        if (!resumed || nowMs <= lastResumedTickMs) return;
        long elapsed = nowMs - lastResumedTickMs;
        lastResumedTickMs = nowMs;
        if (state != State.WAITING_FOR_DATA) return;
        // Saturation also prevents any unexpectedly large clock jump overflow.
        waitedMs += Math.min(elapsed, DATA_WAIT_MS - waitedMs);
        if (waitedMs >= DATA_WAIT_MS) state = State.FINISHED;
    }

    public boolean shouldShowPrompt() {
        return resumed && state == State.READY_TO_SHOW;
    }

    public void onPromptShown() {
        if (shouldShowPrompt()) state = State.SHOWING;
    }

    /** Includes Skip, Back, turning the option off, or starting another task. */
    public void onUserDismissed() {
        state = State.FINISHED;
    }

    /** Once true, the Activity should dismiss any dialog owned by this policy. */
    public boolean isFinished() {
        return state == State.FINISHED;
    }
}
