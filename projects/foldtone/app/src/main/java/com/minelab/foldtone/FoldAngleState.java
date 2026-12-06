package com.minelab.foldtone;

/** The only information sent from the helper: parsed numeric hinge state. */
public final class FoldAngleState {
    public static final int STOPPED = 0, WAITING = 1, RECEIVING = 2, NO_DATA = 3, ERROR = 4;
    public static final int SOURCE_NONE = 0, SOURCE_FOLDING = 1, SOURCE_LID = 2;
    public final boolean running, hasAngle;
    public final double angle;
    public final int source, status;
    public final long count;

    public FoldAngleState(boolean running, boolean hasAngle, double angle, int source, int status, long count) {
        this.running = running;
        this.hasAngle = hasAngle;
        this.angle = angle;
        this.source = source;
        this.status = status;
        this.count = count;
    }

    public boolean isValid() {
        if (count < 0) return false;
        if (hasAngle) {
            return running && status == RECEIVING && count > 0
                && (source == SOURCE_FOLDING || source == SOURCE_LID)
                && !Double.isNaN(angle) && !Double.isInfinite(angle) && angle >= 0 && angle <= 180;
        }
        if (!Double.isNaN(angle) || source != SOURCE_NONE) return false;
        return running ? count == 0 && (status == WAITING || status == NO_DATA)
            : status == STOPPED || status == ERROR;
    }

    public String sourceName() {
        return source == SOURCE_FOLDING ? "folding_angle" : source == SOURCE_LID ? "lid_angle_fusion" : "";
    }

    public static FoldAngleState empty(int status, long count) {
        return new FoldAngleState(status == WAITING || status == NO_DATA, false, Double.NaN, SOURCE_NONE, status, count);
    }
}
