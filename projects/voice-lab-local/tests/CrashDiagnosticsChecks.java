package kr.happycall.voicelab;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/** Host checks for interpretation/privacy boundaries; actual Android exit history needs a device. */
public final class CrashDiagnosticsChecks {
    private static int checks;
    public static void main(String[] args) throws Exception {
        check(CrashDiagnostics.noteworthy(5), "native crash is surfaced");
        check(CrashDiagnostics.noteworthy(3), "explicit LMK is surfaced");
        check(!CrashDiagnostics.noteworthy(10), "user request does not become crash warning");
        check(!CrashDiagnostics.noteworthy(16), "app upgrade does not become crash warning");
        check(!CrashDiagnostics.noteworthy(1), "intentional exit does not become crash warning");
        check("SIGILL".equals(CrashDiagnostics.signalName(4)), "illegal instruction signal retained");
        check("SIGKILL".equals(CrashDiagnostics.signalName(9)), "SIGKILL retained");
        check(CrashDiagnostics.reasonSummary(2, 9).contains("단정할 수 없습니다"), "SIGKILL not assumed LMK");
        check(CrashDiagnostics.reasonSummary(3, 9).contains("메모리 압박에 따른 시스템 종료"), "OS explicit LMK identified");
        check(CrashDiagnostics.reasonSummary(5, 4).contains("SIGILL"), "native illegal instruction visible");
        check(CrashDiagnostics.reasonSummary(5, 4).contains("확정할 수 없습니다"), "native crash not called OOM");
        check("UNRECOGNIZED_900".equals(CrashDiagnostics.reasonName(900)), "unknown future code preserved");
        Throwable failure = new IllegalArgumentException("고객 녹음과 비밀 대본 010-1234-5678", new IllegalStateException("nested sensitive text"));
        String report = CrashDiagnostics.stackLocations(failure);
        check(!report.contains("010-") && !report.contains("비밀") && !report.contains("sensitive"), "exception messages and user text excluded");
        check(report.contains("IllegalArgumentException") && report.contains("IllegalStateException") && report.contains("CrashDiagnosticsChecks.main"), "classes and stack locations retained");
        byte[] small = CrashDiagnostics.utf8Prefix("분석하는 중입니다🙂".repeat(30), 128);
        check(small.length <= 128, "Android process state summary byte bound");
        StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(small));
        checks++;
        System.out.println("PASS " + checks + " diagnostic interpretation/privacy checks");
    }
    private static void check(boolean okay, String name) {
        if (!okay) throw new AssertionError(name);
        checks++;
    }
}
