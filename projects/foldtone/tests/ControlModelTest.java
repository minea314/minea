package com.minelab.foldtone;

/** Run with ordinary Java; no Android device or Android test doubles needed. */
public final class ControlModelTest {
    private static int assertions;

    public static void main(String[] args) {
        defaultChromatic();
        majorScaleAndLimits();
        minorPentatonicAndChromatic();
        inversionAndOctaves();
        continuousPitch();
        hysteresisDoesNotChatter();
        concertPitchAndBend();
        gravityCoordinatesAcrossRotations();
        invalidMeasurementsAreIgnored();
        System.out.println("ControlModelTest PASS: " + assertions + " assertions in 9 behavior groups.");
    }

    private static void defaultChromatic() {
        ControlModel model = new ControlModel();
        equal("default includes every semitone", 3, model.scale);
        equal("twelve semitones plus upper tonic", 13, model.noteCount());
        near("default note transition time", 60, model.transitionMs, 0);
        checkScale(model, new int[] {60, 61, 62, 63, 64, 65, 66, 67, 68, 69, 70, 71, 72});
    }

    private static void majorScaleAndLimits() {
        ControlModel model = new ControlModel();
        model.scale = 0;
        int[] expected = {60, 62, 64, 65, 67, 69, 71, 72};
        equal("major notes including upper tonic", 8, model.noteCount());
        checkScale(model, expected);
        model.updateAngle(-40);
        near("below playable range clamps to C4", 60, model.baseMidi(), 0);
        near("lower clamped fraction", 0, model.fraction(), 0);
        model.updateAngle(360);
        near("above playable range clamps to C5", 72, model.baseMidi(), 0);
        near("upper clamped fraction", 1, model.fraction(), 0);
        textEqual("C5 note label", "C5", model.noteName());
        textEqual("upper tonic solfege", "도", model.solfege());
        textEqual("default range", "C4 – C5", model.rangeLabel());

        model.lowAngle = 60;
        model.highAngle = 150;
        model.resetQuantizer();
        model.updateAngle(60);
        near("custom lower bound", 60, model.baseMidi(), 0);
        model.updateAngle(150);
        near("custom upper bound", 72, model.baseMidi(), 0);
    }

    private static void minorPentatonicAndChromatic() {
        ControlModel model = new ControlModel();
        model.scale = 1;
        checkScale(model, new int[] {60, 62, 63, 65, 67, 68, 70, 72});
        model.scale = 2;
        model.resetQuantizer();
        equal("pentatonic notes including upper tonic", 6, model.noteCount());
        checkScale(model, new int[] {60, 62, 64, 67, 69, 72});
        model.scale = 3;
        model.resetQuantizer();
        checkScale(model, new int[] {60, 61, 62, 63, 64, 65, 66, 67, 68, 69, 70, 71, 72});
        model.resetQuantizer();
        model.updateAngle(angleAtStep(model, 1));
        textEqual("chromatic sharp label", "C♯4", model.noteName());
        textEqual("chromatic sharp solfege", "도♯", model.solfege());
    }

    private static void inversionAndOctaves() {
        ControlModel model = new ControlModel();
        model.scale = 0;
        model.reverseHinge = true;
        model.updateAngle(40);
        near("reversed lower angle is upper tonic", 72, model.baseMidi(), 0);
        model.updateAngle(170);
        near("reversed upper angle is lower tonic", 60, model.baseMidi(), 0);
        model.updateAngle(0);
        near("reversed lower clamp", 72, model.baseMidi(), 0);
        model.updateAngle(200);
        near("reversed upper clamp", 60, model.baseMidi(), 0);
        model.reverseHinge = false;
        model.octave = 3;
        model.octaves = 2;
        model.resetQuantizer();
        equal("two octave major note count", 15, model.noteCount());
        checkScale(model, new int[] {48, 50, 52, 53, 55, 57, 59, 60, 62, 64, 65, 67, 69, 71, 72});
        textEqual("two octave range", "C3 – C5", model.rangeLabel());
        model.scale = 2;
        model.resetQuantizer();
        checkScale(model, new int[] {48, 50, 52, 55, 57, 60, 62, 64, 67, 69, 72});
    }

    private static void continuousPitch() {
        ControlModel model = new ControlModel();
        model.scale = 4;
        model.updateAngle(40);
        near("continuous lower tonic", 60, model.baseMidi(), 0);
        model.updateAngle(105);
        near("continuous midpoint is tritone", 66, model.baseMidi(), 1e-10);
        model.updateAngle(72.5);
        near("continuous quarter range is minor third", 63, model.baseMidi(), 1e-10);
        model.updateAngle(73.8);
        near("continuous has fractional semitones", 63.12, model.baseMidi(), 1e-10);
        equal("continuous clears discrete note index", -1, model.noteIndex());
        model.updateAngle(170);
        near("continuous upper tonic", 72, model.baseMidi(), 0);
        model.octaves = 2;
        model.updateAngle(105);
        near("two octave continuous midpoint", 72, model.baseMidi(), 1e-10);
        model.reverseHinge = true;
        model.updateAngle(72.5);
        near("continuous reversed quarter", 78, model.baseMidi(), 1e-10);
    }

    private static void hysteresisDoesNotChatter() {
        ControlModel model = new ControlModel();
        model.scale = 0;
        model.updateAngle(40);
        model.updateAngle(angleAtStep(model, 0.55));
        near("retain lower note just above nearest-note boundary", 60, model.baseMidi(), 0);
        model.updateAngle(angleAtStep(model, 0.65));
        near("cross upper hysteresis boundary", 62, model.baseMidi(), 0);
        model.updateAngle(angleAtStep(model, 0.45));
        near("retain upper note just below nearest-note boundary", 62, model.baseMidi(), 0);
        model.updateAngle(angleAtStep(model, 0.35));
        near("cross lower hysteresis boundary", 60, model.baseMidi(), 0);
        model.updateAngle(angleAtStep(model, 5.0));
        near("large movement jumps directly to desired note", 69, model.baseMidi(), 0);
        model.resetQuantizer();
        model.updateAngle(angleAtStep(model, 0.55));
        near("reset selects nearest note without old deadband", 62, model.baseMidi(), 0);
    }

    private static void concertPitchAndBend() {
        near("concert A4", 440, ControlModel.midiToFrequency(69), 1e-10);
        near("middle C", 261.6255653005986, ControlModel.midiToFrequency(60), 1e-9);
        near("one octave doubles frequency", 880, ControlModel.midiToFrequency(81), 1e-9);
        ControlModel model = new ControlModel();
        model.scale = 0;
        model.updateAngle(angleAtStep(model, 5));
        near("hinge scale A4 frequency", 440, model.frequency(), 1e-9);
        textEqual("A4 note label", "A4", model.noteName());
        textEqual("A4 solfege", "라", model.solfege());
        double[] neutral = {-1.2, -0.5, 0, 0.5, 1.2};
        for (double tilt : neutral) {
            model.updateTilt(tilt);
            near("deadzone at " + tilt, 0, model.bend(), 0);
            near("deadzone stays concert A", 440, model.frequency(), 1e-9);
        }
        model.updateTilt(13.1);
        near("half positive expressive range", 1, model.bend(), 1e-10);
        model.updateTilt(-13.1);
        near("half negative expressive range", -1, model.bend(), 1e-10);
        model.updateTilt(25);
        near("right lean bends upward", 2, model.bend(), 0);
        near("A plus two semitones is B4", 493.8833012561241, model.frequency(), 1e-9);
        model.updateTilt(-25);
        near("left lean bends downward", -2, model.bend(), 0);
        near("A minus two semitones is G4", 391.99543598174927, model.frequency(), 1e-9);
        model.updateTilt(80);
        near("large tilt saturates bend", 2, model.bend(), 0);
        model.reverseTilt = true;
        model.updateTilt(25);
        near("tilt inversion", -2, model.bend(), 0);
        model.maxBend = 12;
        model.reverseTilt = false;
        model.updateTilt(25);
        near("octave bend doubles A4", 880, model.frequency(), 1e-9);
        model.maxBend = 0;
        model.updateTilt(25);
        near("zero bend range disables tilt", 440, model.frequency(), 1e-9);
    }

    private static void gravityCoordinatesAcrossRotations() {
        double g = 9.80665;
        double side = g * 0.5;
        double up = g * Math.sqrt(3) / 2;
        // These four physical vectors represent the same screen-relative
        // thirty-degree clockwise lean in each display orientation.
        double[][] portraitLike = {
            {-side, up, 0}, {up, side, 0}, {side, -up, 0}, {-up, -side, 0}
        };
        // The same right-edge-down lean while looking down at a flat phone.
        double[][] tableLike = {
            {-side, 0, up}, {0, side, up}, {side, 0, up}, {0, -side, up}
        };
        for (int rotation = 0; rotation < 4; rotation++) {
            double[] a = portraitLike[rotation];
            near("upright right lean rotation " + rotation, 30,
                    ControlModel.screenTilt(a[0], a[1], a[2], rotation), 1e-9);
            near("upright left lean rotation " + rotation, -30,
                    ControlModel.screenTilt(-a[0], -a[1], a[2], rotation), 1e-9);
            double[] b = tableLike[rotation];
            near("flat right lean rotation " + rotation, 30,
                    ControlModel.screenTilt(b[0], b[1], b[2], rotation), 1e-9);
            near("flat neutral rotation " + rotation, 0,
                    ControlModel.screenTilt(0, 0, g, rotation), 1e-9);
        }
        near("upright portrait neutral", 0, ControlModel.screenTilt(0, g, 0, 0), 0);
        near("upright landscape neutral", 0, ControlModel.screenTilt(g, 0, 0, 1), 0);
        near("full right angle", 90, ControlModel.screenTilt(-g, 0, 0, 0), 1e-9);
        near("full left angle", -90, ControlModel.screenTilt(g, 0, 0, 0), 1e-9);
        near("gravity magnitude does not change tilt", 30,
                ControlModel.screenTilt(-side * 2, up * 2, 0, 0), 1e-9);
    }

    private static void invalidMeasurementsAreIgnored() {
        ControlModel model = new ControlModel();
        model.updateAngle(angleAtStep(model, 5));
        model.updateTilt(13.1);
        double beforeFrequency = model.frequency();
        double beforeFraction = model.fraction();
        for (double bad : new double[] {Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY}) {
            model.updateAngle(bad);
            model.updateTilt(bad);
            near("invalid angle retains last valid fraction", beforeFraction, model.fraction(), 0);
            near("invalid sensor does not poison audio frequency", beforeFrequency, model.frequency(), 0);
            nan("invalid gravity x", ControlModel.screenTilt(bad, 0, 9.8, 0));
            nan("invalid gravity y", ControlModel.screenTilt(0, bad, 9.8, 0));
            nan("invalid gravity z", ControlModel.screenTilt(0, 9.8, bad, 0));
        }
        nan("zero gravity has no tilt direction", ControlModel.screenTilt(0, 0, 0, 0));
        nan("near free-fall sample rejected", ControlModel.screenTilt(0.1, 0.1, 0.1, 0));
    }

    private static void checkScale(ControlModel model, int[] expected) {
        equal("scale size", expected.length, model.noteCount());
        for (int i = 0; i < expected.length; i++) {
            model.updateAngle(angleAtStep(model, i));
            near("ascending scale note " + i, expected[i], model.baseMidi(), 0);
            equal("ascending selected index " + i, i, model.noteIndex());
        }
        for (int i = expected.length - 1; i >= 0; i--) {
            model.updateAngle(angleAtStep(model, i));
            near("descending scale note " + i, expected[i], model.baseMidi(), 0);
        }
    }

    private static double angleAtStep(ControlModel model, double step) {
        return model.lowAngle + (model.highAngle - model.lowAngle) * step / (model.noteCount() - 1);
    }

    private static void near(String name, double expected, double actual, double tolerance) {
        assertions++;
        if (!Double.isFinite(actual) || Math.abs(expected - actual) > tolerance)
            throw new AssertionError(name + ": expected " + expected + ", actual " + actual);
    }

    private static void equal(String name, int expected, int actual) {
        assertions++;
        if (expected != actual)
            throw new AssertionError(name + ": expected " + expected + ", actual " + actual);
    }

    private static void textEqual(String name, String expected, String actual) {
        assertions++;
        if (!expected.equals(actual))
            throw new AssertionError(name + ": expected " + expected + ", actual " + actual);
    }

    private static void nan(String name, double actual) {
        assertions++;
        if (!Double.isNaN(actual)) throw new AssertionError(name + ": expected NaN, actual " + actual);
    }
}
