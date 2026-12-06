package com.minelab.foldtone;

import java.util.Arrays;

/** Allocation-free, mono, harmonic synthesizer. No microphone or sampled audio. */
public final class SynthCore {
    private static final double TWO_PI = Math.PI * 2.0;
    private static final int PARTIALS = 12;
    private static final double[][] VOICES = {
        {1.0, .40, .52, .22, .29, .12, .14, .055, .055, .025, .018, .010},
        {1.0, .035, .018, 0, 0, 0, 0, 0, 0, 0, 0, 0},
        {1.0, .50, .3333, .25, .20, .1667, .1429, .125, .1111, .10, .0909, .0833}
    };
    private static final double[][] NORMALIZED = new double[3][PARTIALS];
    static {
        for (int v = 0; v < VOICES.length; v++) {
            double sum = 0.0;
            for (double value : VOICES[v]) sum += Math.abs(value);
            for (int k = 0; k < PARTIALS; k++) NORMALIZED[v][k] = .86 * VOICES[v][k] / sum;
        }
    }

    private final int sampleRate;
    private final double phaseScale;
    private final double bendCoefficient;
    private final double maxFrequency;
    private final double minBaseMidi;
    private final double maxBaseMidi;
    private final double gainCoefficient;
    private final double voiceCoefficient;
    private final double attackStep;
    private final double releaseStep;
    private final double aliasStart;
    private final double aliasWidth;
    private final double[] weights = new double[PARTIALS];
    private double[] targetWeights = NORMALIZED[0];
    private double phase;
    private double frequency = 440.0;
    private double baseMidi = 69.0;
    private double targetBaseMidi = 69.0;
    private double baseStep;
    private int remainingGlideSamples;
    private double bend;
    private double targetBend;
    private float transitionMs = 60f;
    private double gain;
    private double targetGain;
    private double envelope;
    private boolean gate;

    public SynthCore(int sampleRate) {
        if (sampleRate < 8000 || sampleRate > 192000) throw new IllegalArgumentException("sampleRate");
        this.sampleRate = sampleRate;
        phaseScale = TWO_PI / sampleRate;
        bendCoefficient = 1.0 - Math.exp(-1.0 / (.003 * sampleRate));
        maxFrequency = Math.min(8000.0, sampleRate * .4);
        minBaseMidi = frequencyToMidi(20.0);
        maxBaseMidi = frequencyToMidi(maxFrequency);
        gainCoefficient = 1.0 - Math.exp(-1.0 / (.008 * sampleRate));
        voiceCoefficient = 1.0 - Math.exp(-1.0 / (.009 * sampleRate));
        attackStep = 1.0 / (.006 * sampleRate);
        releaseStep = 1.0 / (.016 * sampleRate);
        aliasStart = sampleRate * .40;
        aliasWidth = sampleRate * .08;
        System.arraycopy(targetWeights, 0, weights, 0, PARTIALS);
    }

    /** Compatibility path for frequency-only callers, with a short dezipper. */
    public void setParameters(double frequencyHz, float volume, int timbre, boolean gate) {
        double hz = finite(frequencyHz) ? clamp(frequencyHz, 20.0, maxFrequency) : 440.0;
        setMusicalParameters(frequencyToMidi(hz), 0.0, volume, timbre, gate, 3f);
    }

    /**
     * Called by the audio thread for each small block. Hinge notes use a
     * finite, linear-in-semitones glide; expressive tilt bend follows its own
     * quick smoother. An unchanged target never restarts an in-flight glide.
     */
    public void setMusicalParameters(double noteMidi, double bendSemitones, float volume, int timbre,
            boolean gate, float noteTransitionMs) {
        double nextBase = finite(noteMidi) ? clamp(noteMidi, minBaseMidi, maxBaseMidi) : 69.0;
        double nextBend = finite(bendSemitones) ? clamp(bendSemitones, -48.0, 48.0) : 0.0;
        float nextMs = finite(noteTransitionMs) ? (float)clamp(noteTransitionMs, 0.0, 150.0) : 60f;
        boolean changed = nextBase != targetBaseMidi || nextMs != transitionMs;
        targetBaseMidi = nextBase;
        targetBend = nextBend;
        transitionMs = nextMs;
        if (envelope == 0.0 || (gate && !this.gate)) {
            // A fresh press begins on the current note, never at a stale note/A440.
            snapPitch();
        } else if (changed) {
            if (transitionMs <= 0f) {
                baseMidi = targetBaseMidi;
                baseStep = 0;
                remainingGlideSamples = 0;
                updateFrequency();
            } else {
                remainingGlideSamples = Math.max(1, Math.round(sampleRate * transitionMs / 1000f));
                baseStep = (targetBaseMidi - baseMidi) / remainingGlideSamples;
            }
        }
        targetGain = finite(volume) ? clamp(volume, 0.0, 1.0) : 0.0;
        targetWeights = NORMALIZED[Math.max(0, Math.min(2, timbre))];
        this.gate = gate;
    }

    public void render(float[] output, int offset, int count) {
        if (offset < 0 || count < 0 || offset > output.length - count) throw new IndexOutOfBoundsException();
        if (!gate && envelope == 0.0) {
            Arrays.fill(output, offset, offset + count, 0f);
            snapPitch();
            gain = targetGain;
            System.arraycopy(targetWeights, 0, weights, 0, PARTIALS);
            return;
        }
        for (int i = offset; i < offset + count; i++) {
            if (remainingGlideSamples > 0) {
                baseMidi += baseStep;
                if (--remainingGlideSamples == 0) baseMidi = targetBaseMidi;
            }
            bend += (targetBend - bend) * bendCoefficient;
            updateFrequency();
            gain += (targetGain - gain) * gainCoefficient;
            envelope = gate ? Math.min(1.0, envelope + attackStep) : Math.max(0.0, envelope - releaseStep);
            // One sine/cosine pair produces every harmonic through recurrence.
            double s = Math.sin(phase);
            double c = Math.cos(phase);
            double hs = s;
            double hc = c;
            double signal = 0.0;
            for (int k = 0; k < PARTIALS; k++) {
                weights[k] += (targetWeights[k] - weights[k]) * voiceCoefficient;
                // Remove each partial before it reaches Nyquist, including during pitch bends.
                double antiAlias = clamp(1.0 - (frequency * (k + 1) - aliasStart) / aliasWidth, 0.0, 1.0);
                signal += weights[k] * hs * antiAlias;
                double nextSin = hs * c + hc * s;
                hc = hc * c - hs * s;
                hs = nextSin;
            }
            output[i] = (float) (signal * envelope * gain);
            phase += frequency * phaseScale;
            if (phase >= TWO_PI) phase -= TWO_PI;
        }
    }

    public int getSampleRate() { return sampleRate; }
    public boolean isSilent() { return !gate && envelope == 0.0; }
    /** The frequency actually used for the most recently rendered phase increment. */
    public double getCurrentFrequencyHz() { return frequency; }

    private void snapPitch() {
        baseMidi = targetBaseMidi;
        bend = targetBend;
        baseStep = 0;
        remainingGlideSamples = 0;
        updateFrequency();
    }

    private void updateFrequency() {
        frequency = clamp(440.0 * Math.pow(2.0, (baseMidi + bend - 69.0) / 12.0), 20.0, maxFrequency);
    }

    private static double frequencyToMidi(double hz) { return 69.0 + 12.0 * Math.log(hz / 440.0) / Math.log(2.0); }

    private static boolean finite(double value) { return !Double.isNaN(value) && !Double.isInfinite(value); }
    private static double clamp(double value, double lo, double hi) { return Math.max(lo, Math.min(hi, value)); }
}
