package com.minelab.foldtone;

/** Visual motion only. Musical scales, note quantization and hinge inversion are deliberately absent. */
public final class CharacterMotion {
    // Face geometry normalized to the complete immutable 1254 x 1254 PNG.
    public static final double MOUTH_CENTER_X = .500;
    public static final double MOUTH_CENTER_Y = .650;
    public static final double MOUTH_CLOSED_WIDTH = .220;
    public static final double MOUTH_OPEN_WIDTH = .440;
    public static final double MOUTH_CLOSED_HEIGHT = .009;
    public static final double MOUTH_OPEN_HEIGHT = .240;
    private double targetOpen;
    private double targetTilt;
    private double open;
    private double tilt;

    public void setTargets(double physicalAngleDegrees, double leftRightTiltDegrees) {
        targetOpen = opennessForAngle(physicalAngleDegrees);
        targetTilt = finite(leftRightTiltDegrees) ? clamp(leftRightTiltDegrees / 25.0 * 4.0, -4, 4) : 0;
    }

    public void advance(double elapsedSeconds) {
        if (!finite(elapsedSeconds) || elapsedSeconds <= 0) return;
        double dt = Math.min(elapsedSeconds, 1.0);
        open += (targetOpen - open) * (1.0 - Math.exp(-dt / .055));
        tilt += (targetTilt - tilt) * (1.0 - Math.exp(-dt / .110));
        if (Math.abs(targetOpen - open) < .00001) open = targetOpen;
        if (Math.abs(targetTilt - tilt) < .0001) tilt = targetTilt;
    }

    public double getOpenFraction() { return open; }
    public double getTiltDegrees() { return tilt; }
    public double getTargetOpenFraction() { return targetOpen; }
    public boolean isSettled() { return Math.abs(targetOpen - open) < .00001 && Math.abs(targetTilt - tilt) < .0001; }

    public static double opennessForAngle(double physicalAngleDegrees) {
        return finite(physicalAngleDegrees) ? clamp(physicalAngleDegrees / 180.0, 0, 1) : 0;
    }

    public static double mouthWidth(double openFraction) {
        double p = finite(openFraction) ? clamp(openFraction, 0, 1) : 0;
        return MOUTH_CLOSED_WIDTH + (MOUTH_OPEN_WIDTH - MOUTH_CLOSED_WIDTH) * p;
    }

    public static double mouthHeight(double openFraction) {
        double p = finite(openFraction) ? clamp(openFraction, 0, 1) : 0;
        return MOUTH_CLOSED_HEIGHT + (MOUTH_OPEN_HEIGHT - MOUTH_CLOSED_HEIGHT) * p;
    }

    private static boolean finite(double value) { return !Double.isNaN(value) && !Double.isInfinite(value); }
    private static double clamp(double value, double lo, double hi) { return Math.max(lo, Math.min(hi, value)); }
}
