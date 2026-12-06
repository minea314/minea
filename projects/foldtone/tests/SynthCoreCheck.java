import com.minelab.foldtone.SynthCore;

/** Host-side DSP verification; no Android classes or audio hardware required. */
public final class SynthCoreCheck {
    private static void require(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    private static double frequency(float[] samples, int from, int until, int rate) {
        double first = -1, last = -1;
        int intervals = -1;
        for (int i = from + 1; i < until; i++) {
            if (samples[i - 1] <= 0 && samples[i] > 0) {
                double crossing = i - 1 - samples[i - 1] / (double) (samples[i] - samples[i - 1]);
                if (first < 0) first = crossing;
                last = crossing;
                intervals++;
            }
        }
        require(intervals > 0, "missing cycles");
        return intervals * (double) rate / (last - first);
    }

    private static double bin(float[] samples, int frequency, int rate) {
        double re = 0, im = 0;
        for (int i = 0; i < samples.length; i++) {
            double phase = 2 * Math.PI * frequency * i / rate;
            re += samples[i] * Math.cos(phase);
            im += samples[i] * Math.sin(phase);
        }
        return 2 * Math.hypot(re, im) / samples.length;
    }

    public static void main(String[] args) {
        final int sr = 48000;
        SynthCore core = new SynthCore(sr);
        float[] samples = new float[sr];
        core.render(samples, 0, samples.length);
        for (float sample : samples) require(sample == 0f, "audible before first gate");
        for (double expected : new double[] {130.812783, 261.625565, 440, 880, 1046.50226, 2093.00452, 4186.00904}) {
            core.setParameters(expected, 1, 1, true);
            core.render(samples, 0, samples.length);
            double measured = frequency(samples, sr / 4, sr, sr);
            double cents = 1200 * Math.log(measured / expected) / Math.log(2);
            require(Math.abs(cents) < .05, "tuning error at " + expected + ": " + cents + " cents");
            System.out.printf("Tuning %.6f Hz -> %.6f Hz (%.5f cents)%n", expected, measured, cents);
        }
        core.setParameters(440, 1, 0, false);
        core.render(samples, 0, samples.length);
        require(core.isSilent(), "release did not finish");
        for (int i = sr / 25; i < samples.length; i++) require(samples[i] == 0f, "release tail stuck");

        double max = 0;
        float[] block = new float[192];
        for (int i = 0; i < 1800; i++) {
            double f = 20 + (i * 137 % 3980);
            core.setParameters(f, (i % 5 == 0) ? 0f : 1f, i % 3, i % 17 != 0);
            core.render(block, 0, block.length);
            for (float sample : block) {
                require(!Float.isNaN(sample) && !Float.isInfinite(sample), "nonfinite sample");
                max = Math.max(max, Math.abs(sample));
                require(Math.abs(sample) <= .8601, "clipping / headroom violated");
            }
        }
        System.out.printf("Rapid parameter / gate sweep: max absolute sample %.6f (bound 0.86)%n", max);
        core.setParameters(Double.NaN, Float.NaN, Integer.MAX_VALUE, true);
        core.render(block, 0, block.length);
        for (float sample : block) require(!Float.isNaN(sample) && !Float.isInfinite(sample), "invalid inputs leaked to PCM");

        core = new SynthCore(sr);
        core.setParameters(3899, 1, 2, true);
        core.render(samples, 0, samples.length);
        core.render(samples, 0, samples.length);
        double fundamental = bin(samples, 3899, sr);
        double alias = bin(samples, 1212, sr); // 48 kHz - (12 * 3899 Hz)
        require(fundamental > .1, "high fundamental missing");
        require(alias / fundamental < .0001, "12th harmonic alias is audible");
        System.out.printf("Alias rejection: fundamental %.6f, aliased 12th %.9f%n", fundamental, alias);
        System.out.println("PASS: tuning, initial silence, finite release, headroom, invalid-input handling, anti-aliasing");
    }
}
