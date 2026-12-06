import com.minelab.foldtone.SamsungAngleParser;
import java.util.Locale;

/** Pure parser tests: format variants, validation, age gates, monotonicity. */
public final class SamsungAngleLogTest {
    private static final long NOW_MS = 1_792_000_000_000L;
    private static final long NOW_NS = 900_000_000_000L;
    private static int checks;

    private static void require(boolean condition, String description) {
        checks++;
        if (!condition) throw new AssertionError(description);
    }

    private static String line(long epochMs, long bootNs, String sensor, String values) {
        return String.format(Locale.US, "%.3f  1000  1234 I sensors-hal: [0]%s ts=%d ns value [ %s]",
            epochMs / 1000.0, sensor, bootNs, values);
    }

    private static SamsungAngleParser.Reading parse(String text, long previousNs) {
        return SamsungAngleParser.parse(text, NOW_MS, NOW_NS, previousNs);
    }

    public static void main(String[] args) {
        SamsungAngleParser.Reading r = parse(line(NOW_MS, NOW_NS, "folding_angle", "89/0"), 0);
        require(r != null && r.angle == 89 && r.source.equals("folding_angle"), "folding record");
        require(r.bootTimestampNs == NOW_NS && r.epochTimestampMs == NOW_MS, "timestamps preserved");
        r = parse(line(NOW_MS, NOW_NS, "lid_angle_fusion", "2/ 82/3"), 0);
        require(r != null && r.angle == 82 && r.source.equals("lid_angle_fusion"), "lid angle is second number");
        r = parse(" 1792000000.000  1000 123 I sensors-hal : [1] lid_angle_fusion\tts = 900000000000 ns value [ 2 / 82.5 / 3 ]", 0);
        require(r != null && r.angle == 82.5, "realistic spaces and tabs");
        require(parse(line(NOW_MS, NOW_NS, "folding_angle", "0/0"), 0) != null, "closed endpoint");
        require(parse(line(NOW_MS, NOW_NS, "folding_angle", "180/0"), 0) != null, "open endpoint");
        for (String value : new String[] {"-0.1", "180.01", "NaN", "Infinity", "1e309", "not-an-angle"}) {
            require(parse(line(NOW_MS, NOW_NS, "folding_angle", value + "/0"), 0) == null, "reject invalid angle " + value);
        }
        require(parse(line(NOW_MS - 2001, NOW_NS, "folding_angle", "90/0"), 0) == null, "stale log epoch");
        require(parse(line(NOW_MS + 101, NOW_NS, "folding_angle", "90/0"), 0) == null, "future log epoch");
        require(parse(line(NOW_MS, NOW_NS - 2_000_000_001L, "folding_angle", "90/0"), 0) == null, "stale boot sample");
        require(parse(line(NOW_MS, NOW_NS + 100_000_001L, "folding_angle", "90/0"), 0) == null, "future boot sample");
        require(parse(line(NOW_MS - 2000, NOW_NS - 2_000_000_000L, "folding_angle", "90/0"), 0) != null, "inclusive old boundary");
        require(parse(line(NOW_MS + 100, NOW_NS + 100_000_000L, "folding_angle", "90/0"), 0) != null, "inclusive future boundary");
        require(parse(line(NOW_MS, NOW_NS - 1, "folding_angle", "90/0"), NOW_NS) == null, "out of order sample");
        require(parse(line(NOW_MS, NOW_NS, "lid_angle_fusion", "2/90/3"), NOW_NS) != null, "same-time second source");
        require(parse(line(NOW_MS, 0, "folding_angle", "90/0"), 0) == null, "zero boot time");
        require(parse(line(NOW_MS, NOW_NS, "hinge_angle", "90/0"), 0) == null, "unrelated sensor ignored");
        require(parse(line(NOW_MS, NOW_NS, "folding_angle", "90/0").replace("sensors-hal:", "OtherApp:"), 0) == null, "unrelated tag ignored");
        require(parse("1792000000.000 1000 123 I sensors-hal: [0]folding_angle device_mode(0 -> 1)", 0) == null, "hall/posture line not an angle");
        require(parse("permission denied", 0) == null, "process error text ignored");
        require(parse(null, 0) == null, "null ignored");
        require(parse(line(NOW_MS, NOW_NS, "folding_angle", "90/0").replace("900000000000", "999999999999999999999999999"), 0) == null, "overflow timestamp ignored");
        require(parse(line(NOW_MS, NOW_NS, "folding_angle", "90/0"), NOW_NS + 1) == null, "new session must explicitly reset monotonic reference");
        require(parse(line(NOW_MS, NOW_NS, "folding_angle", "90/0"), 0) != null, "fresh session accepts sample");
        System.out.println("PASS Samsung angle parser: " + checks + " format, timestamp, monotonicity and invalid-input checks");
    }
}
