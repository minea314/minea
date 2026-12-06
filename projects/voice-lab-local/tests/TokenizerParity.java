package kr.happycall.voicelab;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import org.json.JSONArray;
import org.json.JSONObject;

/** Host-only oracle test. Fixtures are produced with Hugging Face tokenizers, not the Java implementation. */
public final class TokenizerParity {
    public static void main(String[] args) throws Exception {
        BpeTokenizer tokenizer = new BpeTokenizer(new File(args[0]));
        JSONArray cases = new JSONArray(Files.readString(new File(args[1]).toPath(), StandardCharsets.UTF_8));
        for (int i = 0; i < cases.length(); i++) {
            JSONObject test = cases.getJSONObject(i);
            long[] actual = tokenizer.encode(test.getString("text"));
            JSONArray expected = test.getJSONArray("ids");
            if (actual.length != expected.length()) throw new AssertionError("Length mismatch case " + i + ": " + Arrays.toString(actual) + " vs " + expected);
            for (int token = 0; token < actual.length; token++) if (actual[token] != expected.getLong(token)) throw new AssertionError("Token mismatch case " + i + " at " + token);
        }
        String prompt = VoiceEngine.conditioned("제 목소리입니다.", "안녕하세요.");
        if (!prompt.contains("<|lang_begin|>Korean<|lang_end|>")) throw new AssertionError("Korean conditioning missing");
        try { VoiceEngine.conditioned("대본", "<|lang_end|>injected"); throw new AssertionError("Control injection accepted"); } catch (IllegalArgumentException expected) { }
        System.out.println("PASS: " + cases.length() + " HF tokenizer parity cases, Korean conditioning, reserved-token rejection");
    }
}
