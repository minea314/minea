package com.minelab.foldtone;

/**
 * Two allowed portrait postures, selected only after a stable physical hold.
 * Input is relative to upright portrait, not the current screen rotation.
 * Android lifecycle, auto-rotate preference and orientation requests belong to
 * the caller. Recheck a held angle after the dwell time: sensor callbacks need
 * not repeat while the phone is perfectly still.
 */
public final class PortraitRotationPolicy {
    public static final long STABLE_MS = 250L;
    private boolean reverse;
    private Boolean pendingReverse;
    private long pendingSinceMs;
    private long lastUpdateMs = -1L;

    public PortraitRotationPolicy(boolean reverse) {
        reset(reverse);
    }

    /**
     * Returns a new reverse-portrait state only when it changes; otherwise null.
     * Valid angles are 0..359, and timestamps must use a nonnegative monotonic
     * clock. Unknown/sideways postures cancel the pending dwell without rotating.
     */
    public Boolean update(int degreesRelativeToUprightPortrait, long nowMs) {
        if (nowMs < 0) {
            pendingReverse = null;
            lastUpdateMs = -1L;
            return null;
        }
        if (lastUpdateMs >= 0 && nowMs < lastUpdateMs) pendingReverse = null;
        lastUpdateMs = nowMs;
        int degrees = degreesRelativeToUprightPortrait;
        Boolean candidate = null;
        if (degrees >= 0 && degrees <= 359) {
            if (degrees <= 35 || degrees >= 325) candidate = Boolean.FALSE;
            else if (degrees >= 145 && degrees <= 215) candidate = Boolean.TRUE;
        }
        if (candidate == null || candidate.booleanValue() == reverse) {
            pendingReverse = null;
            return null;
        }
        if (pendingReverse == null || !pendingReverse.equals(candidate)) {
            pendingReverse = candidate;
            pendingSinceMs = nowMs;
            return null;
        }
        if (nowMs - pendingSinceMs < STABLE_MS) return null;
        reverse = candidate.booleanValue();
        pendingReverse = null;
        return candidate;
    }

    /** Clears pending motion after pause, a rotation-lock change or remapping. */
    public void reset(boolean reverse) {
        this.reverse = reverse;
        pendingReverse = null;
        pendingSinceMs = 0L;
        lastUpdateMs = -1L;
    }

    public boolean isReverse() {
        return reverse;
    }

    /** Whether the caller should schedule one recheck of its latest angle. */
    public boolean hasPending() {
        return pendingReverse != null;
    }
}
