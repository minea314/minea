package com.minelab.foldtone;

/** Pure controller: hinge -> scale, screen-relative gravity -> pitch bend. */
public final class ControlModel {
    public static final String[] SCALE_NAMES = {"장음계 · 도레미", "단음계", "펜타토닉 · 5음", "반음계 · 12음", "연속 음정"};
    public static final String[] TIMBRE_NAMES = {"보이스 · 와아", "부드러운 사인", "밝은 신스"};
    private static final int[][] INTERVALS = {
        {0, 2, 4, 5, 7, 9, 11}, {0, 2, 3, 5, 7, 8, 10}, {0, 2, 4, 7, 9},
        {0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11}
    };
    private static final String[] NOTES = {"C", "C♯", "D", "D♯", "E", "F", "F♯", "G", "G♯", "A", "A♯", "B"};
    private static final String[] SOLFEGE = {"도", "도♯", "레", "레♯", "미", "파", "파♯", "솔", "솔♯", "라", "라♯", "시"};

    public int scale = 3, octave = 4, octaves = 1, timbre = 0;
    public double lowAngle = 40, highAngle = 170, maxBend = 2, tiltAtMax = 25;
    public boolean reverseHinge = false, reverseTilt = false;
    public float volume = 0.55f;
    /** Time for the synth to reach a new hinge-selected note; tilt bend stays independent. */
    public float transitionMs = 60f;
    private int stableIndex = -1;
    private double baseMidi = 60, bend = 0, fraction = 0;

    public static double clamp(double x, double lo, double hi) {
        return Math.max(lo, Math.min(hi, x));
    }
    public static boolean finite(double value) {
        return !Double.isNaN(value) && !Double.isInfinite(value);
    }
    public void resetQuantizer() { stableIndex = -1; }

    public int noteCount() {
        return scale == 4 ? 12 * octaves + 1 : INTERVALS[Math.max(0, Math.min(3, scale))].length * octaves + 1;
    }
    private int offsetAt(int index) {
        int[] steps = INTERVALS[Math.max(0, Math.min(3, scale))];
        return (index / steps.length) * 12 + steps[index % steps.length];
    }
    public void updateAngle(double angle) {
        if (!finite(angle)) return;
        fraction = clamp((angle - lowAngle) / Math.max(20, highAngle - lowAngle), 0, 1);
        if (reverseHinge) fraction = 1 - fraction;
        double root = 12 * (octave + 1);
        if (scale == 4) {
            baseMidi = root + fraction * 12 * octaves;
            stableIndex = -1;
        } else {
            int count = noteCount();
            double step = fraction * (count - 1);
            int nearest = (int) Math.round(step);
            // A small deadband prevents jitter between adjacent scale notes.
            if (stableIndex < 0 || stableIndex >= count || Math.abs(step - stableIndex) > 0.60)
                stableIndex = Math.max(0, Math.min(count - 1, nearest));
            baseMidi = root + offsetAt(stableIndex);
        }
    }
    public void updateTilt(double neutralRelativeDegrees) {
        if (!finite(neutralRelativeDegrees)) return;
        double degrees = reverseTilt ? -neutralRelativeDegrees : neutralRelativeDegrees;
        double magnitude = Math.max(0, Math.abs(degrees) - 1.2);
        bend = Math.signum(degrees) * clamp(magnitude / Math.max(3, tiltAtMax - 1.2), 0, 1) * maxBend;
    }
    public double frequency() { return midiToFrequency(baseMidi + bend); }
    public double baseMidi() { return baseMidi; }
    public double bend() { return bend; }
    public double fraction() { return fraction; }
    public int noteIndex() { return stableIndex; }
    public String noteName() { return midiName((int)Math.round(baseMidi)); }
    public String solfege() { return SOLFEGE[Math.floorMod((int)Math.round(baseMidi), 12)]; }
    public String rangeLabel() { return midiName(12 * (octave + 1)) + " – " + midiName(12 * (octave + 1 + octaves)); }
    public static String midiName(int midi) { return NOTES[Math.floorMod(midi, 12)] + (midi / 12 - 1); }
    public static double midiToFrequency(double midi) { return 440.0 * Math.pow(2, (midi - 69) / 12.0); }

    /** rotation uses Surface.ROTATION_* numeric values (0, 1, 2, 3). */
    public static double screenTilt(double gx, double gy, double gz, int rotation) {
        if (!finite(gx) || !finite(gy) || !finite(gz)) return Double.NaN;
        if (gx * gx + gy * gy + gz * gz < 1) return Double.NaN;
        double sx = gx, sy = gy;
        switch (rotation) {
            case 1: sx = -gy; sy = gx; break;
            case 2: sx = -gx; sy = -gy; break;
            case 3: sx = gy; sy = -gx; break;
            default: break;
        }
        return Math.toDegrees(Math.atan2(-sx, Math.sqrt(sy * sy + gz * gz)));
    }
}
