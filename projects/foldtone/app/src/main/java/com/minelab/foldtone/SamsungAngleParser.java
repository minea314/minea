package com.minelab.foldtone;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Parses only the two Samsung hinge HAL records; retains no log text. */
public final class SamsungAngleParser {
    private static final Pattern EPOCH = Pattern.compile("^\\s*(\\d{9,}(?:\\.\\d+)?)\\s+");
    private static final Pattern TAG = Pattern.compile("(?:^|\\s)sensors-hal\\s*:\\s*");
    private static final String NUMBER = "([+-]?(?:\\d+(?:\\.\\d*)?|\\.\\d+))";
    private static final Pattern FOLD = Pattern.compile(
        "\\]\\s*folding_angle\\s+ts\\s*=\\s*(\\d+)\\s+ns\\s+value\\s*\\[\\s*" + NUMBER + "\\s*/");
    private static final Pattern LID = Pattern.compile(
        "\\]\\s*lid_angle_fusion\\s+ts\\s*=\\s*(\\d+)\\s+ns\\s+value\\s*\\[\\s*\\d+\\s*/\\s*" + NUMBER + "\\s*/");
    public static final long MAX_AGE_NS = 2_000_000_000L;
    public static final long FUTURE_ALLOWANCE_NS = 100_000_000L;

    public static final class Reading {
        public final double angle;
        public final String source;
        public final long bootTimestampNs;
        public final long epochTimestampMs;

        private Reading(double angle, String source, long bootTimestampNs, long epochTimestampMs) {
            this.angle = angle;
            this.source = source;
            this.bootTimestampNs = bootTimestampNs;
            this.epochTimestampMs = epochTimestampMs;
        }
    }

    private SamsungAngleParser() { }

    /**
     * Rejects stale buffered records, unreasonable future times, and samples
     * older than the last accepted sensor timestamp. Same-time samples from
     * the two different sensors remain valid.
     */
    public static Reading parse(String line, long nowEpochMs, long nowBootNs, long lastBootNs) {
        if (line == null || line.length() > 4096 || nowBootNs < 0 || nowEpochMs <= 0) return null;
        Matcher epochMatcher = EPOCH.matcher(line);
        if (!epochMatcher.find()) return null;
        Matcher tagMatcher = TAG.matcher(line);
        if (!tagMatcher.find()) return null;
        String body = line.substring(tagMatcher.end());
        Matcher valueMatcher = FOLD.matcher(body);
        String source = "folding_angle";
        if (!valueMatcher.find()) {
            valueMatcher = LID.matcher(body);
            source = "lid_angle_fusion";
            if (!valueMatcher.find()) return null;
        }
        try {
            double epochSeconds = Double.parseDouble(epochMatcher.group(1));
            if (!finite(epochSeconds) || epochSeconds <= 0 || epochSeconds > Long.MAX_VALUE / 1000.0) return null;
            long epochMs = (long)Math.floor(epochSeconds * 1000.0);
            long epochAge = nowEpochMs - epochMs;
            if (epochAge < -100 || epochAge > 2000) return null;
            long bootNs = Long.parseLong(valueMatcher.group(1));
            if (bootNs <= 0 || bootNs < lastBootNs) return null;
            // Timestamps are nonnegative, so these comparisons cannot overflow.
            if (bootNs > nowBootNs) {
                if (bootNs - nowBootNs > FUTURE_ALLOWANCE_NS) return null;
            } else if (nowBootNs - bootNs > MAX_AGE_NS) return null;
            double angle = Double.parseDouble(valueMatcher.group(2));
            if (!finite(angle) || angle < 0 || angle > 180) return null;
            return new Reading(angle, source, bootNs, epochMs);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static boolean finite(double value) { return !Double.isNaN(value) && !Double.isInfinite(value); }
}
