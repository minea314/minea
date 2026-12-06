package kr.happycall.voicelab;

import java.io.IOException;

/** Pure preflight checks; this test intentionally never constructs/loads a native ORT engine. */
public final class RegistrationLengthChecks {
    private static int checks;
    public static void main(String[] args) throws Exception {
        reject(-1); reject(0); reject(VoiceEngine.SAMPLE_RATE - 1);
        accept(VoiceEngine.SAMPLE_RATE);
        accept(VoiceEngine.SAMPLE_RATE * 3);
        accept(VoiceEngine.SAMPLE_RATE * VoiceEngine.MAX_REFERENCE_SECONDS);
        reject(VoiceEngine.SAMPLE_RATE * VoiceEngine.MAX_REFERENCE_SECONDS + 1);
        reject(VoiceEngine.SAMPLE_RATE * 20);
        reject(Integer.MAX_VALUE);
        System.out.println("PASS " + checks + " whole-reference duration boundary checks; native engine not constructed");
    }
    private static void accept(int samples) throws Exception {
        VoiceEngine.validateRegistrationLength(samples); checks++;
    }
    private static void reject(int samples) throws Exception {
        try { VoiceEngine.validateRegistrationLength(samples); }
        catch (IOException expected) { checks++; return; }
        throw new AssertionError("Unexpectedly accepted " + samples + " samples");
    }
}
