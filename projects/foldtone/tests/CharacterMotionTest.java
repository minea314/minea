import com.minelab.foldtone.CharacterMotion;

/** Physical hinge mapping and frame-rate independence of visual smoothing. */
public final class CharacterMotionTest {
    private static int checks;
    private static void require(boolean condition, String reason) {
        checks++;
        if (!condition) throw new AssertionError(reason);
    }
    private static double settle(int fps) {
        CharacterMotion motion = new CharacterMotion();
        motion.setTargets(180, 25);
        for (int i = 0; i < fps / 4; i++) motion.advance(1.0 / fps);
        return motion.getOpenFraction();
    }
    public static void main(String[] args) {
        require(CharacterMotion.opennessForAngle(0) == 0, "closed hinge closes mouth");
        require(CharacterMotion.opennessForAngle(90) == .5, "90 degrees is half-open");
        require(CharacterMotion.opennessForAngle(180) == 1, "flat hinge fully opens mouth");
        require(CharacterMotion.opennessForAngle(-12) == 0, "low clamp");
        require(CharacterMotion.opennessForAngle(220) == 1, "high clamp");
        require(CharacterMotion.opennessForAngle(Double.NaN) == 0, "invalid data neutral");
        require(CharacterMotion.opennessForAngle(Double.POSITIVE_INFINITY) == 0, "infinite data neutral");
        double lastWidth = 0, lastHeight = 0;
        for (double physicalAngle : new double[] {0, 90, 180}) {
            double open = CharacterMotion.opennessForAngle(physicalAngle);
            double width = CharacterMotion.mouthWidth(open), height = CharacterMotion.mouthHeight(open);
            require(width > lastWidth && height > lastHeight, "both mouth dimensions grow with hinge");
            require(CharacterMotion.MOUTH_CENTER_Y - height / 2 >= .53 - 1e-10, "mouth below eyes");
            require(CharacterMotion.MOUTH_CENTER_Y + height / 2 <= .77 + 1e-10, "mouth above lower body");
            require(CharacterMotion.MOUTH_CENTER_X - width / 2 >= .28 - 1e-10
                && CharacterMotion.MOUTH_CENTER_X + width / 2 <= .72 + 1e-10, "mouth centered inside cheeks");
            lastWidth = width; lastHeight = height;
        }
        double last = -1;
        for (int angle = 0; angle <= 180; angle++) {
            double value = CharacterMotion.opennessForAngle(angle);
            require(value > last, "strictly monotonic physical angle " + angle);
            last = value;
        }
        // 24/60/120 divide a quarter second exactly; equal elapsed time must agree.
        require(Math.abs(settle(24) - settle(60)) < 1e-10, "24 vs 60 fps");
        require(Math.abs(settle(60) - settle(120)) < 1e-10, "60 vs 120 fps");
        CharacterMotion motion = new CharacterMotion();
        motion.setTargets(180, 200);
        double previous = 0;
        for (int i = 0; i < 100; i++) {
            motion.advance(1.0 / 60.0);
            require(motion.getOpenFraction() >= previous && motion.getOpenFraction() <= 1, "opening has no overshoot");
            previous = motion.getOpenFraction();
        }
        require(motion.getTiltDegrees() <= 4 && motion.getTiltDegrees() > 3.99, "body roll bounded");
        motion.setTargets(Double.NaN, Double.NaN);
        previous = motion.getOpenFraction();
        for (int i = 0; i < 100; i++) {
            motion.advance(1.0 / 60.0);
            require(motion.getOpenFraction() <= previous && motion.getOpenFraction() >= 0, "invalid data closes gracefully");
            previous = motion.getOpenFraction();
        }
        require(motion.getOpenFraction() == 0 && motion.isSettled(), "fully neutral after invalid input");
        System.out.println("PASS character motion: " + checks + " physical mapping and time-based smoothing checks");
    }
}
