package kr.happycall.voicelab;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** An original reader for the pinned Hugging Face byte-level BPE tokenizer format. */
public final class BpeTokenizer {
    private final Map<String, Integer> vocabulary = new HashMap<>(170000);
    private final AddedNode added = new AddedNode();
    private final char[] byteCharacters = new char[256];
    private final int[] byteIds = new int[256];
    private final MergeTable merges;
    private final Pattern pieces;
    private final int beginning, ending, size;
    private final Map<String, int[]> cache = new LinkedHashMap<String, int[]>(256, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, int[]> entry) { return size() > 512; }
    };

    public BpeTokenizer(File source) throws IOException {
        try {
            JSONObject document = new JSONObject(new String(Files.readAllBytes(source.toPath()), StandardCharsets.UTF_8));
            JSONObject model = document.getJSONObject("model");
            require(document.isNull("normalizer") && "BPE".equals(model.getString("type")) && model.getBoolean("ignore_merges"), "지원하지 않는 토크나이저 형식입니다.");
            require(model.isNull("dropout") && !model.optBoolean("byte_fallback") && model.isNull("unk_token"), "토크나이저 설정이 다릅니다.");
            JSONObject pre = document.getJSONObject("pre_tokenizer");
            JSONArray stages = pre.getJSONArray("pretokenizers");
            require("Sequence".equals(pre.getString("type")) && stages.length() == 2, "토크나이저 전처리 설정이 다릅니다.");
            JSONObject split = stages.getJSONObject(0), bytes = stages.getJSONObject(1);
            require("Split".equals(split.getString("type")) && "Isolated".equals(split.getString("behavior")) && !split.getBoolean("invert"), "토크나이저 분리 설정이 다릅니다.");
            require("ByteLevel".equals(bytes.getString("type")) && !bytes.getBoolean("add_prefix_space") && !bytes.getBoolean("use_regex"), "토크나이저 바이트 설정이 다릅니다.");
            pieces = compilePieces(split.getJSONObject("pattern").getString("Regex"));

            JSONObject vocab = model.getJSONObject("vocab");
            Iterator<String> keys = vocab.keys();
            int largest = -1;
            while (keys.hasNext()) {
                String token = keys.next();
                int id = vocab.getInt(token);
                require(id >= 0 && id < 129992, "잘못된 토큰 번호입니다.");
                vocabulary.put(token, id);
                largest = Math.max(largest, id);
            }
            boolean[] direct = new boolean[256];
            for (int b = 33; b <= 126; b++) direct[b] = true;
            for (int b = 161; b <= 172; b++) direct[b] = true;
            for (int b = 174; b <= 255; b++) direct[b] = true;
            int extra = 256;
            for (int b = 0; b < 256; b++) {
                byteCharacters[b] = (char) (direct[b] ? b : extra++);
                Integer id = vocabulary.get(String.valueOf(byteCharacters[b]));
                require(id != null, "바이트 토큰이 누락되었습니다.");
                byteIds[b] = id;
            }
            JSONArray rules = model.getJSONArray("merges");
            merges = new MergeTable(rules.length());
            for (int rank = 0; rank < rules.length(); rank++) {
                Object entry = rules.get(rank);
                String left, right;
                if (entry instanceof JSONArray) {
                    JSONArray pair = (JSONArray) entry;
                    require(pair.length() == 2, "잘못된 BPE 병합 규칙입니다.");
                    left = pair.getString(0); right = pair.getString(1);
                } else {
                    String pair = (String) entry;
                    int delimiter = pair.indexOf(' ');
                    require(delimiter > 0 && delimiter < pair.length() - 1, "잘못된 BPE 병합 규칙입니다.");
                    left = pair.substring(0, delimiter); right = pair.substring(delimiter + 1);
                }
                Integer a = vocabulary.get(left), b = vocabulary.get(right), result = vocabulary.get(left + right);
                require(a != null && b != null && result != null, "BPE 어휘와 병합 규칙이 일치하지 않습니다.");
                merges.put(a, b, rank, result);
            }
            JSONArray special = document.getJSONArray("added_tokens");
            Map<String, Integer> specialIds = new HashMap<>();
            for (int i = 0; i < special.length(); i++) {
                JSONObject token = special.getJSONObject(i);
                require(!token.getBoolean("single_word") && !token.getBoolean("lstrip") && !token.getBoolean("rstrip") && !token.getBoolean("normalized"), "특수 토큰 처리 설정이 다릅니다.");
                String spelling = token.getString("content");
                int id = token.getInt("id");
                require(!spelling.isEmpty() && id >= 0 && id < 129992, "잘못된 특수 토큰입니다.");
                added.insert(spelling, id);
                specialIds.put(spelling, id);
                largest = Math.max(largest, id);
            }
            String[] controls = {"<|caption_begin|>", "<|caption_end|>", "<|lang_begin|>", "<|lang_end|>", "<|accent_begin|>", "<|accent_end|>", "<|speaker_start|>", "<|speaker_end|>"};
            for (int i = 0; i < controls.length; i++) require(Integer.valueOf(129984 + i).equals(specialIds.get(controls[i])), "음성 모델 제어 토큰이 호환되지 않습니다.");
            JSONObject post = document.getJSONObject("post_processor");
            JSONArray sequence = post.getJSONArray("single");
            require("TemplateProcessing".equals(post.getString("type")) && sequence.length() == 3 && "A".equals(sequence.getJSONObject(1).getJSONObject("Sequence").getString("id")), "문장 토큰 설정이 다릅니다.");
            String startName = sequence.getJSONObject(0).getJSONObject("SpecialToken").getString("id");
            String endName = sequence.getJSONObject(2).getJSONObject("SpecialToken").getString("id");
            beginning = post.getJSONObject("special_tokens").getJSONObject(startName).getJSONArray("ids").getInt(0);
            ending = post.getJSONObject("special_tokens").getJSONObject(endName).getJSONArray("ids").getInt(0);
            require(beginning == 128000 && ending == 128001 && largest == 129991, "문장 경계 토큰이 호환되지 않습니다.");
            size = largest + 1;
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("토크나이저를 읽을 수 없습니다: " + e.getMessage(), e);
        }
    }

    public int vocabularySize() { return size; }

    /**
     * Android already uses Unicode character classes and rejects the desktop-only
     * flag that requests them. Make the whitespace property explicit so the same
     * expression also keeps its Unicode meaning on the desktop verification JVM.
     * IsWhite_Space is supported on Android 10+, below this app's API 31 minimum.
     * UNICODE_CASE is supported on Android and preserves Unicode folding on Java.
     */
    static Pattern compilePieces(String expression) {
        String portable = expression.replace("\\s", "\\p{IsWhite_Space}")
                .replace("\\S", "\\P{IsWhite_Space}");
        return Pattern.compile(portable, Pattern.UNICODE_CASE);
    }

    /** Single-sequence encoding, including one BOS and one EOS token. Call on the inference worker. */
    public long[] encode(String text) {
        List<Integer> output = new ArrayList<>();
        output.add(beginning);
        int plainStart = 0, index = 0;
        while (index < text.length()) {
            AddedMatch match = added.match(text, index);
            if (match == null) { index++; continue; }
            ordinary(text.substring(plainStart, index), output);
            output.add(match.id);
            index = match.end;
            plainStart = index;
        }
        ordinary(text.substring(plainStart), output);
        output.add(ending);
        long[] ids = new long[output.size()];
        for (int i = 0; i < ids.length; i++) ids[i] = output.get(i);
        return ids;
    }

    private void ordinary(String value, List<Integer> destination) {
        Matcher matcher = pieces.matcher(value);
        int last = 0;
        while (matcher.find()) {
            if (matcher.start() > last) emit(value.substring(last, matcher.start()), destination);
            emit(matcher.group(), destination);
            last = matcher.end();
        }
        if (last < value.length()) emit(value.substring(last), destination);
    }

    private void emit(String piece, List<Integer> destination) {
        int[] tokens = cache.get(piece);
        if (tokens == null) {
            byte[] utf8 = piece.getBytes(StandardCharsets.UTF_8);
            char[] escaped = new char[utf8.length];
            for (int i = 0; i < utf8.length; i++) escaped[i] = byteCharacters[utf8[i] & 255];
            Integer direct = vocabulary.get(new String(escaped));
            if (direct != null) {
                tokens = new int[]{direct};
            } else {
                int[] pending = new int[utf8.length];
                for (int i = 0; i < utf8.length; i++) pending[i] = byteIds[utf8[i] & 255];
                int length = pending.length;
                while (length > 1) {
                    int bestPosition = -1, bestRank = Integer.MAX_VALUE, bestToken = -1;
                    for (int i = 0; i < length - 1; i++) {
                        int slot = merges.find(pending[i], pending[i + 1]);
                        if (slot >= 0 && merges.ranks[slot] < bestRank) {
                            bestPosition = i; bestRank = merges.ranks[slot]; bestToken = merges.results[slot];
                        }
                    }
                    if (bestPosition < 0) break;
                    pending[bestPosition] = bestToken;
                    System.arraycopy(pending, bestPosition + 2, pending, bestPosition + 1, length - bestPosition - 2);
                    length--;
                }
                tokens = Arrays.copyOf(pending, length);
            }
            cache.put(piece, tokens);
        }
        for (int token : tokens) destination.add(token);
    }

    private static void require(boolean pass, String message) throws IOException { if (!pass) throw new IOException(message); }

    private static final class AddedMatch {
        final int id, end;
        AddedMatch(int id, int end) { this.id = id; this.end = end; }
    }
    private static final class AddedNode {
        final Map<Character, AddedNode> children = new HashMap<>();
        int id = -1;
        void insert(String value, int token) {
            AddedNode node = this;
            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                AddedNode next = node.children.get(c);
                if (next == null) { next = new AddedNode(); node.children.put(c, next); }
                node = next;
            }
            node.id = token;
        }
        AddedMatch match(String value, int offset) {
            AddedNode node = this;
            AddedMatch result = null;
            for (int i = offset; i < value.length(); i++) {
                node = node.children.get(value.charAt(i));
                if (node == null) break;
                if (node.id >= 0) result = new AddedMatch(node.id, i + 1);
            }
            return result;
        }
    }
    private static final class MergeTable {
        final long[] pairs;
        final int[] ranks, results;
        final int mask;
        MergeTable(int count) {
            int capacity = 1;
            while (capacity < count * 2) capacity <<= 1;
            pairs = new long[capacity]; ranks = new int[capacity]; results = new int[capacity]; mask = capacity - 1;
        }
        private int bucket(long key) {
            key ^= key >>> 33; key *= 0xff51afd7ed558ccdL; key ^= key >>> 33;
            return ((int) key) & mask;
        }
        void put(int left, int right, int rank, int merged) {
            long key = (((long) left << 32) | (right & 0xffffffffL)) + 1;
            int slot = bucket(key);
            while (pairs[slot] != 0 && pairs[slot] != key) slot = (slot + 1) & mask;
            if (pairs[slot] == 0 || rank < ranks[slot]) {
                pairs[slot] = key; ranks[slot] = rank; results[slot] = merged;
            }
        }
        int find(int left, int right) {
            long key = (((long) left << 32) | (right & 0xffffffffL)) + 1;
            int slot = bucket(key);
            while (pairs[slot] != 0) {
                if (pairs[slot] == key) return slot;
                slot = (slot + 1) & mask;
            }
            return -1;
        }
    }
}
