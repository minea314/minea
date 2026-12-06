package kr.happycall.voicelab;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;
import org.json.JSONObject;

/** Exports the production pre-tokenizer pattern for the independent ICU4C host check. */
public final class TokenizerPatternExport {
    public static void main(String[] args) throws Exception {
        JSONObject tokenizer = new JSONObject(Files.readString(Path.of(args[0]), StandardCharsets.UTF_8));
        String expression = tokenizer.getJSONObject("pre_tokenizer").getJSONArray("pretokenizers")
                .getJSONObject(0).getJSONObject("pattern").getString("Regex");
        Pattern compiled = BpeTokenizer.compilePieces(expression);
        JSONObject result = new JSONObject();
        result.put("pattern", compiled.pattern());
        result.put("java_flags", compiled.flags());
        result.put("android_flag_note", "Android ignores the accepted UNICODE_CASE flag; ICU is tested with native flags zero.");
        if ((compiled.flags() & 256) != 0) throw new AssertionError("Unsupported Android Unicode-class flag returned");
        Files.writeString(Path.of(args[1]), result.toString(2), StandardCharsets.UTF_8);
        System.out.println("PASS: production pattern exported without Android's unsupported flag");
    }
}
