package com.minelab.foldtone;

/** Physical posture traces for portrait-only orientation changes. */
public final class PortraitRotationPolicyTest {
    private static int checks;

    private static void require(boolean condition, String description) {
        checks++;
        if (!condition) throw new AssertionError(description);
    }

    private static void noChange(Boolean result, String description) {
        require(result == null, description);
    }

    private static void changed(Boolean result, boolean expected, String description) {
        require(result != null && result.booleanValue() == expected, description);
    }

    private static void stablePortraitBands() {
        for (int angle : new int[] {145, 146, 180, 214, 215}) {
            PortraitRotationPolicy p = new PortraitRotationPolicy(false);
            require(!p.isReverse(), "launch remains upright before physical confirmation");
            require(!p.hasPending(), "launch has no dwell to schedule");
            noChange(p.update(angle, 0), "reverse hold starts at " + angle);
            require(p.hasPending(), "reverse hold requests a stationary-angle recheck");
            noChange(p.update(angle, 249), "reverse does not change one millisecond early");
            changed(p.update(angle, 250), true, "inclusive reverse band confirms at250ms");
            require(p.isReverse(), "reverse selection retained");
            require(!p.hasPending(), "completed flip leaves no recheck pending");
            noChange(p.update(angle, 1000), "held reverse posture requests only one change");
        }
        for (int angle : new int[] {0, 1, 34, 35, 325, 326, 359}) {
            PortraitRotationPolicy p = new PortraitRotationPolicy(true);
            noChange(p.update(angle, 100), "upright hold starts at " + angle);
            noChange(p.update(angle, 349), "upright does not change one millisecond early");
            changed(p.update(angle, 350), false, "inclusive upright band confirms at250ms");
            require(!p.isReverse(), "upright selection retained");
            noChange(p.update(angle, 10000), "held upright posture requests only one change");
        }
    }

    private static void sidewaysAndUnknownDoNotRotate() {
        for (boolean initial : new boolean[] {false, true}) {
            for (int angle : new int[] {-1, Integer.MIN_VALUE, 36, 90, 144, 216, 270, 324, 360,
                    361, Integer.MAX_VALUE}) {
                PortraitRotationPolicy p = new PortraitRotationPolicy(initial);
                noChange(p.update(angle, 0), "sideways/invalid starts no rotation: " + angle);
                noChange(p.update(angle, 5000), "sideways/invalid cannot become portrait by waiting");
                require(p.isReverse() == initial, "sideways/invalid preserves previous portrait");
                require(!p.hasPending(), "sideways/invalid never schedules a recheck");
            }
        }
    }

    private static void motionMustStayInTheTargetBand() {
        PortraitRotationPolicy p = new PortraitRotationPolicy(false);
        noChange(p.update(180, 100), "start reverse hold");
        noChange(p.update(145, 200), "motion inside reverse band keeps stable target");
        noChange(p.update(215, 349), "motion inside band still waits250ms");
        changed(p.update(160, 350), true, "entire reverse band counts as same target");
        noChange(p.update(359, 500), "start upright near wraparound");
        noChange(p.update(0, 600), "wraparound within upright band preserves dwell");
        changed(p.update(35, 750), false, "upright wraparound completes one stable dwell");

        for (int interruption : new int[] {0, 36, 90, 144, 216, 270, 324, -1, 360}) {
            PortraitRotationPolicy interrupted = new PortraitRotationPolicy(false);
            noChange(interrupted.update(180, 1000), "begin target before interrupted hold");
            noChange(interrupted.update(interruption, 1249), "interruption cannot finish old dwell");
            require(!interrupted.hasPending(), "interruption cancels scheduled dwell");
            noChange(interrupted.update(180, 1250), "return to reverse starts a fresh dwell");
            noChange(interrupted.update(180, 1499), "old dwell is not carried across interruption");
            changed(interrupted.update(180, 1500), true, "new full dwell succeeds after interruption");
        }
    }

    private static void aCompleteTurnNeverRequestsLandscape() {
        PortraitRotationPolicy p = new PortraitRotationPolicy(false);
        int[] angles = {0, 25, 60, 90, 120, 145, 170, 180};
        long[] times = {0, 100, 200, 300, 400, 500, 650, 750};
        for (int i = 0; i < angles.length - 1; i++)
            noChange(p.update(angles[i], times[i]), "turn through landscape keeps current portrait");
        changed(p.update(180, 750), true, "half-turn becomes reverse only after stable portrait band");
        noChange(p.update(225, 850), "return through landscape retains reverse");
        noChange(p.update(270, 950), "landscape270 never produces an orientation request");
        noChange(p.update(315, 1050), "near-upright but outside band retains reverse");
        noChange(p.update(325, 1150), "enter upright band");
        changed(p.update(0, 1400), false, "complete turn returns to upright");
    }

    private static void lifecycleResetsDiscardOldDwell() {
        PortraitRotationPolicy p = new PortraitRotationPolicy(false);
        noChange(p.update(180, 100), "start dwell before pause/lock");
        p.reset(false);
        require(!p.hasPending(), "lifecycle reset cancels a queued recheck");
        noChange(p.update(180, 1000), "resume/unlock starts a fresh hold");
        noChange(p.update(180, 1249), "paused time cannot finish old hold");
        changed(p.update(180, 1250), true, "fresh hold can select reverse after resume");
        noChange(p.update(0, 1300), "start upright hold before remapping");
        p.reset(true);
        require(p.isReverse(), "reset preserves the currently requested reverse portrait");
        noChange(p.update(0, 1500), "panel/remapping reset removes pending upright hold");
        changed(p.update(0, 1750), false, "remapped stable upright hold still works");
    }

    private static void timestampsCannotCreateEarlyFlips() {
        PortraitRotationPolicy p = new PortraitRotationPolicy(false);
        noChange(p.update(180, 1000), "begin timed hold");
        noChange(p.update(180, 1200), "200ms insufficient");
        noChange(p.update(180, 900), "regression restarts dwell without a flip");
        noChange(p.update(180, 1149), "regressed clock cannot reuse prior200ms");
        changed(p.update(180, 1150), true, "fresh250ms succeeds after regression");

        PortraitRotationPolicy duplicate = new PortraitRotationPolicy(false);
        noChange(duplicate.update(180, 0), "timestamp zero is a valid start");
        for (int i = 0; i < 5; i++) noChange(duplicate.update(180, 0), "duplicate time adds no dwell");
        noChange(duplicate.update(180, 249), "duplicate callbacks do not accelerate dwell");
        changed(duplicate.update(180, 250), true, "normal elapsed dwell completes after duplicates");

        PortraitRotationPolicy invalid = new PortraitRotationPolicy(false);
        noChange(invalid.update(180, 100), "begin hold before invalid clock");
        noChange(invalid.update(180, -1), "negative clock is invalid");
        noChange(invalid.update(180, Long.MIN_VALUE), "minimum clock does not overflow");
        noChange(invalid.update(180, 350), "valid clock restarts after invalid time");
        noChange(invalid.update(180, 599), "invalid time cannot contribute dwell");
        changed(invalid.update(180, 600), true, "full valid dwell after invalid time works");

        PortraitRotationPolicy longUptime = new PortraitRotationPolicy(false);
        noChange(longUptime.update(180, Long.MAX_VALUE - 250), "large monotonic timestamp starts hold");
        noChange(longUptime.update(180, Long.MAX_VALUE - 1), "large timestamp does not flip early");
        changed(longUptime.update(180, Long.MAX_VALUE), true, "large timestamp difference remains safe");
    }

    public static void main(String[] args) {
        stablePortraitBands();
        sidewaysAndUnknownDoNotRotate();
        motionMustStayInTheTargetBand();
        aCompleteTurnNeverRequestsLandscape();
        lifecycleResetsDiscardOldDwell();
        timestampsCannotCreateEarlyFlips();
        System.out.println("PASS portrait rotation policy: " + checks
                + " posture/dwell/no-landscape/lifecycle/clock checks");
    }
}
