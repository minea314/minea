package com.minelab.foldtone;

/** Startup and permission-lifecycle scenarios without an Android runtime. */
public final class UnfoldPromptPolicyTest {
    private static int checks;

    private static void require(boolean value, String description) {
        checks++;
        if (!value) throw new AssertionError(description);
    }

    private static UnfoldPromptPolicy resumed() {
        UnfoldPromptPolicy policy = new UnfoldPromptPolicy(true);
        policy.onResume(0);
        return policy;
    }

    private static void disabledAndUnmeasured() {
        UnfoldPromptPolicy disabled = new UnfoldPromptPolicy(false);
        disabled.onResume(0);
        disabled.onAngle(0, true, 100);
        require(disabled.isFinished() && !disabled.shouldShowPrompt(),
                "disabled/restored launch never asks to unfold");

        UnfoldPromptPolicy absent = resumed();
        absent.tick(5999);
        require(!absent.isFinished() && !absent.shouldShowPrompt(),
                "no physical data is not a closed phone");
        absent.tick(6000);
        require(absent.isFinished(), "no-data opportunity expires after six resumed seconds");
        absent.onAngle(0, true, 6001);
        require(!absent.shouldShowPrompt(), "late data cannot create a surprise prompt");

        UnfoldPromptPolicy manual = resumed();
        for (double angle : new double[] {0, 10, 90, 180}) manual.onAngle(angle, false, 100);
        require(!manual.isFinished() && !manual.shouldShowPrompt(),
                "manual closed and open controls cannot decide physical posture");
        for (double angle : new double[] {-0.01, 360.01, Double.NaN,
                Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY}) {
            manual.onAngle(angle, true, 100);
            require(!manual.isFinished() && !manual.shouldShowPrompt(),
                    "invalid readings cannot decide posture: " + angle);
        }
        manual.tick(6000);
        require(manual.isFinished(), "invalid/manual readings cannot extend the data timeout");
    }

    private static void closedThenOpened() {
        for (double closed : new double[] {0, 0.1, 9.999, 10}) {
            UnfoldPromptPolicy policy = resumed();
            policy.onAngle(closed, true, 800);
            require(policy.shouldShowPrompt(), "closed threshold includes " + closed);
            policy.onPromptShown();
            require(!policy.shouldShowPrompt() && !policy.isFinished(),
                    "shown dialog stays active without another show request");
            for (double partial : new double[] {0, 10, 10.001, 20, 29.999}) {
                policy.onAngle(partial, true, 900);
                require(!policy.isFinished(), "opening hysteresis retains prompt at " + partial);
            }
            policy.onAngle(90, false, 1000);
            require(!policy.isFinished(), "manual opening cannot dismiss a physical fold prompt");
            policy.tick(100000);
            require(!policy.isFinished(), "known closed phone waits for opening rather than data timeout");
            policy.onAngle(30, true, 100001);
            require(policy.isFinished(), "opening to 30 degrees dismisses without requiring flatness");
            policy.onAngle(0, true, 100002);
            require(!policy.shouldShowPrompt(), "reclosing during the same launch does not ask again");
        }
        UnfoldPromptPolicy deferred = resumed();
        deferred.onAngle(0, true, 100);
        deferred.onAngle(30, true, 101);
        require(deferred.isFinished() && !deferred.shouldShowPrompt(),
                "opening before the host shows the queued dialog cancels it");
    }

    private static void alreadyUsable() {
        for (double open : new double[] {10.001, 12, 30, 90, 180, 360}) {
            UnfoldPromptPolicy policy = resumed();
            policy.onAngle(open, true, 800);
            require(policy.isFinished() && !policy.shouldShowPrompt(),
                    "initially not closed is already usable: " + open);
            policy.onAngle(0, true, 900);
            require(!policy.shouldShowPrompt(), "closing later is not another startup");
        }
    }

    private static void permissionPause() {
        UnfoldPromptPolicy awaiting = resumed();
        awaiting.onPause(1000);
        awaiting.tick(30000);
        require(!awaiting.isFinished(), "long Android permission pause consumes no data wait time");
        awaiting.onResume(30000);
        awaiting.tick(34999);
        require(!awaiting.isFinished(), "wait resumes with the remaining five seconds");
        awaiting.tick(35000);
        require(awaiting.isFinished(), "resumed intervals add up to the six-second timeout");

        UnfoldPromptPolicy deferred = resumed();
        deferred.onPause(500);
        deferred.onAngle(0, true, 10000);
        require(!deferred.shouldShowPrompt() && !deferred.isFinished(),
                "physical closed data during consent remains pending");
        deferred.onPromptShown();
        deferred.onResume(20000);
        require(deferred.shouldShowPrompt(), "queued prompt is shown only after resume");
        deferred.onPromptShown();
        deferred.onPause(20001);
        deferred.onAngle(29, true, 30000);
        require(!deferred.isFinished(), "consent pause preserves an existing prompt");
        deferred.onAngle(30, true, 31000);
        require(deferred.isFinished(), "opening during pause marks existing prompt for dismissal");
        deferred.onResume(32000);
        require(!deferred.shouldShowPrompt(), "opened-during-consent phone is never prompted again");

        UnfoldPromptPolicy openedBeforeResume = resumed();
        openedBeforeResume.onPause(100);
        openedBeforeResume.onAngle(0, true, 200);
        openedBeforeResume.onAngle(90, true, 300);
        openedBeforeResume.onResume(400);
        require(openedBeforeResume.isFinished() && !openedBeforeResume.shouldShowPrompt(),
                "closed then opened under consent never flashes a stale dialog");
    }

    private static void consumedLaunch() {
        for (int phase = 0; phase < 3; phase++) {
            UnfoldPromptPolicy stopped = resumed();
            if (phase >= 1) stopped.onAngle(0, true, 100);
            if (phase >= 2) stopped.onPromptShown();
            stopped.onBackground();
            stopped.onResume(1000);
            stopped.onAngle(0, true, 1100);
            require(stopped.isFinished() && !stopped.shouldShowPrompt(),
                    "real background consumes waiting/queued/shown startup phase " + phase);

            UnfoldPromptPolicy skipped = resumed();
            if (phase >= 1) skipped.onAngle(0, true, 100);
            if (phase >= 2) skipped.onPromptShown();
            skipped.onUserDismissed();
            skipped.onPause(200);
            skipped.onResume(300);
            skipped.onAngle(0, true, 400);
            require(skipped.isFinished() && !skipped.shouldShowPrompt(),
                    "deliberate dismissal/action consumes startup phase " + phase);
        }
        UnfoldPromptPolicy nextLaunch = resumed();
        nextLaunch.onAngle(0, true, 800);
        require(nextLaunch.shouldShowPrompt(), "a fresh launch gets its own opportunity");
    }

    private static void duplicateLifecycleCallbacks() {
        UnfoldPromptPolicy policy = resumed();
        policy.onResume(2000);
        policy.onResume(3000);
        policy.onPause(4000);
        policy.onPause(20000);
        policy.onResume(30000);
        policy.tick(31999);
        require(!policy.isFinished(), "duplicate lifecycle events do not reset or double-count wait");
        policy.tick(32000);
        require(policy.isFinished(), "repeated resumes still respect total foreground timeout");

        UnfoldPromptPolicy monotonic = resumed();
        monotonic.tick(2000);
        monotonic.tick(1000);
        monotonic.tick(5999);
        require(!monotonic.isFinished(), "a backward timestamp cannot double-count elapsed time");
        monotonic.tick(6000);
        require(monotonic.isFinished(), "clock recovery preserves the original time budget");
    }

    public static void main(String[] args) {
        disabledAndUnmeasured();
        closedThenOpened();
        alreadyUsable();
        permissionPause();
        consumedLaunch();
        duplicateLifecycleCallbacks();
        System.out.println("PASS startup unfold policy: " + checks
                + " physical-posture/consent/dismissal/timeout checks");
    }
}
