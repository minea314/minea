import com.minelab.foldtone.SynthCore;
import java.util.Arrays;

/** Musical response tests, including pitch measured from rendered PCM cycles. */
public final class SynthGlideTest {
    private static int assertions;
    private static void require(boolean condition, String message) {
        assertions++;
        if (!condition) throw new AssertionError(message);
    }
    private static void near(double actual, double expected, double tolerance, String message) {
        require(Double.isFinite(actual) && Math.abs(actual - expected) <= tolerance,
            message + ": actual=" + actual + ", expected=" + expected);
    }
    private static double hz(double midi) { return 440 * Math.pow(2, (midi - 69) / 12); }
    private static double midi(double hz) { return 69 + 12 * Math.log(hz / 440) / Math.log(2); }
    private static float[] render(SynthCore synth, int frames) {
        float[] pcm = new float[frames];
        synth.render(pcm, 0, frames);
        return pcm;
    }
    private static SynthCore started(int rate, double note, float transition) {
        SynthCore synth = new SynthCore(rate);
        synth.setMusicalParameters(note, 0, 1, 1, true, transition);
        render(synth, rate / 10);
        return synth;
    }

    public static void main(String[] args) {
        defaultDurationAndRegisterIndependence();
        identicalTargetsDoNotRestartGlide();
        interruptedGlideDoesNotJump();
        zeroTimeAndBendIndependence();
        silentAndFreshGateHaveNoStaleSweep();
        measuredPcmFollowsMusicalGlide();
        System.out.println("SynthGlideTest PASS: " + assertions + " assertions in 6 response groups.");
    }

    private static void defaultDurationAndRegisterIndependence() {
        for (int rate : new int[] {32000, 44100, 48000, 96000}) {
            SynthCore low = started(rate, 57, 60);
            SynthCore high = started(rate, 69, 60);
            low.setMusicalParameters(69, 0, 1, 1, true, 60);
            high.setMusicalParameters(81, 0, 1, 1, true, 60);
            near(low.getCurrentFrequencyHz(), 220, 1e-9, "retarget has no immediate pitch step");
            render(low, rate * 30 / 1000);
            render(high, rate * 30 / 1000);
            near(midi(low.getCurrentFrequencyHz()), 63, 1e-8, "halfway octave at 30 ms, rate " + rate);
            near(high.getCurrentFrequencyHz() / low.getCurrentFrequencyHz(), 2, 1e-10, "same glide at different register");
            render(low, rate * 30 / 1000);
            render(high, rate * 30 / 1000);
            near(low.getCurrentFrequencyHz(), 440, 1e-9, "arrives exactly after 60 ms");
            near(high.getCurrentFrequencyHz(), 880, 1e-9, "higher endpoint");
        }
        SynthCore synth = started(48000, 69, 60);
        synth.setMusicalParameters(70, 0, 1, 1, true, 60);
        double previous = 69;
        float[] one = new float[1];
        for (int i = 0; i < 2880; i++) {
            synth.render(one, 0, 1);
            double current = midi(synth.getCurrentFrequencyHz());
            require(current >= previous - 1e-10 && current <= 70 + 1e-10, "semitone glide is monotone without overshoot");
            require(current - previous < .001, "no abrupt one-semitone jump");
            previous = current;
        }
        near(previous, 70, 1e-9, "one semitone reaches exact target");
    }

    private static void identicalTargetsDoNotRestartGlide() {
        for (int block : new int[] {64, 192, 1024}) {
            SynthCore once = started(48000, 60, 60);
            SynthCore repeated = started(48000, 60, 60);
            once.setMusicalParameters(72, 0, 1, 1, true, 60);
            float[] expected = render(once, 4800);
            float[] actual = new float[4800];
            for (int at = 0; at < actual.length; at += block) {
                repeated.setMusicalParameters(72, 0, 1, 1, true, 60);
                repeated.render(actual, at, Math.min(block, actual.length - at));
            }
            require(Arrays.equals(actual, expected), "same PCM despite repeated target and block size " + block);
            near(repeated.getCurrentFrequencyHz(), hz(72), 1e-9, "no asymptotic/stuck transition");
        }
    }

    private static void interruptedGlideDoesNotJump() {
        SynthCore synth = started(48000, 60, 60);
        synth.setMusicalParameters(72, 0, 1, 1, true, 60);
        render(synth, 960); // 20 ms: now at E4.
        near(midi(synth.getCurrentFrequencyHz()), 64, 1e-8, "interrupted start pitch");
        double before = synth.getCurrentFrequencyHz();
        synth.setMusicalParameters(55, 0, 1, 1, true, 60);
        near(synth.getCurrentFrequencyHz(), before, 0, "reversal doesn't jump at target update");
        render(synth, 1);
        double first = midi(synth.getCurrentFrequencyHz());
        require(first < 64 && first > 63.99, "reversal starts smoothly from current pitch");
        render(synth, 2879);
        near(midi(synth.getCurrentFrequencyHz()), 55, 1e-9, "reversed glide arrives in its requested duration");
    }

    private static void zeroTimeAndBendIndependence() {
        SynthCore instant = started(48000, 69, 60);
        instant.setMusicalParameters(76, 0, 1, 1, true, 0);
        near(instant.getCurrentFrequencyHz(), hz(76), 1e-9, "0 ms gives immediate target");
        render(instant, 100);
        near(instant.getCurrentFrequencyHz(), hz(76), 1e-9, "0 ms remains stable");
        SynthCore slowNote = started(48000, 69, 150);
        SynthCore fastNote = started(48000, 69, 0);
        slowNote.setMusicalParameters(69, 2, 1, 1, true, 150);
        fastNote.setMusicalParameters(69, 2, 1, 1, true, 0);
        float[] a = render(slowNote, 432); // 9 ms.
        float[] b = render(fastNote, 432);
        require(Arrays.equals(a, b), "tilt bend response is independent of hinge-glide setting");
        double bendAt9ms = midi(slowNote.getCurrentFrequencyHz()) - 69;
        require(bendAt9ms > 1.89 && bendAt9ms < 2, "tilt reaches over 94.5% in 9 ms");
        render(slowNote, 288);
        require(midi(slowNote.getCurrentFrequencyHz()) > 70.98, "tilt stays responsive despite 150 ms note glide");
    }

    private static void silentAndFreshGateHaveNoStaleSweep() {
        SynthCore synth = new SynthCore(48000);
        synth.setMusicalParameters(48, 0, 1, 1, false, 150);
        float[] silent = render(synth, 2000);
        for (float sample : silent) require(sample == 0, "no sound before gate");
        near(synth.getCurrentFrequencyHz(), hz(48), 1e-9, "silent control follows target immediately");
        synth.setMusicalParameters(84, 0, 1, 1, true, 150);
        near(synth.getCurrentFrequencyHz(), hz(84), 1e-9, "first press snaps to selected note");
        render(synth, 2000);
        synth.setMusicalParameters(84, 0, 1, 1, false, 150);
        render(synth, 48); // Press again before the release tail finishes.
        synth.setMusicalParameters(55, -1, 1, 1, true, 150);
        near(synth.getCurrentFrequencyHz(), hz(54), 1e-9, "new gate never sweeps from old release note");
        synth.setMusicalParameters(55, -1, 1, 1, false, 150);
        render(synth, 2000);
        require(synth.isSilent(), "release still finishes");
    }

    private static void measuredPcmFollowsMusicalGlide() {
        final int rate = 48000;
        SynthCore synth = started(rate, 69, 60);
        synth.setMusicalParameters(81, 0, 1, 1, true, 60);
        float[] pcm = render(synth, 2880);
        double previousCrossing = -1;
        int measuredCycles = 0;
        double maxErrorCents = 0;
        for (int i = 1; i < pcm.length; i++) {
            require(Float.isFinite(pcm[i]) && Math.abs(pcm[i]) < .87, "gliding PCM remains finite with headroom");
            if (pcm[i - 1] <= 0 && pcm[i] > 0) {
                double crossing = i - 1 - pcm[i - 1] / (double)(pcm[i] - pcm[i - 1]);
                if (previousCrossing > 0) {
                    double midpoint = (previousCrossing + crossing) * .5;
                    if (midpoint > rate * .005 && midpoint < rate * .055) {
                        double measuredHz = rate / (crossing - previousCrossing);
                        double expectedHz = 440 * Math.pow(2, (midpoint + .5) / (rate * .060));
                        double cents = 1200 * Math.log(measuredHz / expectedHz) / Math.log(2);
                        maxErrorCents = Math.max(maxErrorCents, Math.abs(cents));
                        measuredCycles++;
                    }
                }
                previousCrossing = crossing;
            }
        }
        require(measuredCycles >= 25, "enough actual PCM periods measured through glide");
        require(maxErrorCents < 2.0, "rendered PCM follows semitone-domain glide, max error=" + maxErrorCents);
        System.out.printf("PCM transition: %d measured periods, maximum contour error %.4f cents%n", measuredCycles, maxErrorCents);
    }
}
