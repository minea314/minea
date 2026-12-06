import com.minelab.foldtone.FoldAngleState;

/** Rejects malformed or stale-looking IPC states before they can drive audio. */
public final class FoldAngleStateTest {
    private static int checks;
    private static void require(boolean value, String description) {
        checks++;
        if (!value) throw new AssertionError(description);
    }
    public static void main(String[] args) {
        require(FoldAngleState.empty(FoldAngleState.WAITING, 0).isValid(), "waiting");
        require(FoldAngleState.empty(FoldAngleState.NO_DATA, 0).isValid(), "healthy waiting for sensor");
        require(FoldAngleState.empty(FoldAngleState.ERROR, 12).isValid(), "error clears angle, keeps count");
        require(FoldAngleState.empty(FoldAngleState.STOPPED, 0).isValid(), "stopped");
        for (int source : new int[] {FoldAngleState.SOURCE_FOLDING, FoldAngleState.SOURCE_LID}) {
            for (double angle : new double[] {0, 85.5, 180})
                require(new FoldAngleState(true, true, angle, source, FoldAngleState.RECEIVING, 1).isValid(), "valid measured angle");
        }
        for (double angle : new double[] {-1, 180.01, Double.NaN, Double.POSITIVE_INFINITY})
            require(!new FoldAngleState(true, true, angle, 1, FoldAngleState.RECEIVING, 1).isValid(), "bad angle");
        require(!new FoldAngleState(true, true, 90, 8, FoldAngleState.RECEIVING, 1).isValid(), "unknown source");
        require(!new FoldAngleState(true, true, 90, 1, FoldAngleState.RECEIVING, 0).isValid(), "unobserved angle");
        require(!new FoldAngleState(false, true, 90, 1, FoldAngleState.RECEIVING, 1).isValid(), "angle after service exit");
        require(!new FoldAngleState(true, false, 90, 0, FoldAngleState.WAITING, 0).isValid(), "old angle while invalid");
        require(!new FoldAngleState(true, false, Double.NaN, 1, FoldAngleState.WAITING, 0).isValid(), "old source while invalid");
        require(!FoldAngleState.empty(FoldAngleState.WAITING, 2).isValid(), "missing sample after count");
        require(!FoldAngleState.empty(99, 0).isValid(), "unknown status");
        require(!FoldAngleState.empty(FoldAngleState.STOPPED, -1).isValid(), "negative count");
        System.out.println("PASS Shizuku transport state: " + checks + " valid/error/invalid-state checks");
    }
}
