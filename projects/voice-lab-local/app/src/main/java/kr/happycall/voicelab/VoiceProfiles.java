package kr.happycall.voicelab;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

/** App-private reference profiles. Acoustic tokens are conditioning data, not trained weights. */
public final class VoiceProfiles {
    public static final String ENCODER_SHA256 = "ae0364957dd52df283e88baea8ea09d1f1f34b579cd53d2806b38290ebc03b57";
    public static final int MAX_TRANSCRIPT_CHARS = 500;
    public static final int MAX_FRAMES = 375;
    public static final int CODEBOOKS = 16;
    public static final int CODEBOOK_SIZE = 2048;
    private static final int SCHEMA_VERSION = 1;
    private static final int MAX_JSON_BYTES = 256 * 1024;
    private static final Pattern ID = Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");

    public static final class Profile {
        public final String id;
        public final String name;
        public final String transcript;
        public final long[][] codes;
        public final long createdAt;
        public final String encoderSha256;

        private Profile(String id, String name, String transcript, long[][] codes, long createdAt) {
            this.id = id;
            this.name = name;
            this.transcript = transcript;
            this.codes = copyCodes(codes);
            this.createdAt = createdAt;
            this.encoderSha256 = ENCODER_SHA256;
        }

        public int frameCount() { return codes.length; }
        public double durationSeconds() { return codes.length / 12.5; }
    }

    private final File directory;
    private int skippedInvalidCount;

    public VoiceProfiles(File appFilesDir) {
        if (appFilesDir == null) throw new IllegalArgumentException("appFilesDir == null");
        directory = new File(appFilesDir, "voice_profiles");
    }

    /** Newest first. A corrupt/incompatible profile never becomes an inference input. */
    public synchronized List<Profile> list() throws IOException {
        ensureDirectory();
        skippedInvalidCount = 0;
        File[] files = directory.listFiles((parent, name) -> name.endsWith(".json"));
        if (files == null) throw new IOException("저장된 목소리 목록을 읽을 수 없습니다.");
        List<Profile> result = new ArrayList<>();
        for (File file : files) {
            String filename = file.getName();
            String id = filename.substring(0, filename.length() - 5);
            if (!ID.matcher(id).matches()) { skippedInvalidCount++; continue; }
            try {
                result.add(read(file, id));
            } catch (IOException | JSONException | IllegalArgumentException error) {
                skippedInvalidCount++;
            }
        }
        result.sort(Comparator.comparingLong((Profile profile) -> profile.createdAt).reversed());
        return result;
    }

    public synchronized int getSkippedInvalidCount() { return skippedInvalidCount; }

    /** Writes a new UUID profile atomically; an incomplete write is never listed. */
    public synchronized Profile save(String name, String transcript, long[][] codes) throws IOException {
        validateText(name, transcript);
        validateCodes(codes);
        ensureDirectory();
        Profile profile = new Profile(UUID.randomUUID().toString(), name.trim(), transcript.trim(), codes,
                System.currentTimeMillis());
        final byte[] bytes;
        try {
            bytes = toJson(profile).toString().getBytes(StandardCharsets.UTF_8);
        } catch (JSONException error) {
            throw new IOException("목소리 프로필을 만들지 못했습니다.", error);
        }
        if (bytes.length > MAX_JSON_BYTES) throw new IOException("목소리 프로필이 너무 큽니다.");
        File temporary = new File(directory, profile.id + ".json.tmp");
        File destination = new File(directory, profile.id + ".json");
        try {
            try (FileOutputStream output = new FileOutputStream(temporary)) {
                output.write(bytes);
                output.getFD().sync();
            }
            if (!temporary.renameTo(destination)) throw new IOException("목소리 프로필을 저장하지 못했습니다.");
        } finally {
            temporary.delete();
        }
        return profile;
    }

    public synchronized boolean delete(Profile profile) throws IOException {
        if (profile == null) throw new IllegalArgumentException("profile == null");
        return delete(profile.id);
    }

    public synchronized boolean delete(String id) throws IOException {
        if (id == null || !ID.matcher(id).matches()) throw new IllegalArgumentException("목소리 식별자가 올바르지 않습니다.");
        File file = new File(directory, id + ".json");
        if (!file.exists()) return false;
        if (!file.delete()) throw new IOException("저장된 목소리 프로필을 삭제하지 못했습니다.");
        return true;
    }

    public static void validateCodes(long[][] codes) {
        if (codes == null || codes.length < 1 || codes.length > MAX_FRAMES) {
            throw new IllegalArgumentException("참조 음성 코드는 1–375 프레임이어야 합니다.");
        }
        for (long[] frame : codes) {
            if (frame == null || frame.length != CODEBOOKS) {
                throw new IllegalArgumentException("참조 음성의 코드북 수는 16개여야 합니다.");
            }
            for (long code : frame) {
                if (code < 0 || code >= CODEBOOK_SIZE) throw new IllegalArgumentException("참조 음성 코드 범위가 올바르지 않습니다.");
            }
        }
    }

    private static void validateText(String name, String transcript) {
        if (name == null || name.trim().isEmpty() || name.length() > 60) {
            throw new IllegalArgumentException("목소리 이름은 1–60자로 입력해 주세요.");
        }
        if (transcript == null || transcript.trim().isEmpty() || transcript.length() > MAX_TRANSCRIPT_CHARS) {
            throw new IllegalArgumentException("녹음에서 읽은 문장을 1–500자로 입력해 주세요.");
        }
        for (int i = 0; i < transcript.length(); i++) {
            char c = transcript.charAt(i);
            if (c < 32 && c != '\n' && c != '\r' && c != '\t') {
                throw new IllegalArgumentException("녹음 문장에 지원하지 않는 제어 문자가 있습니다.");
            }
        }
    }

    private Profile read(File file, String expectedId) throws IOException, JSONException {
        long length = file.length();
        if (length < 2 || length > MAX_JSON_BYTES) throw new IOException("목소리 프로필 크기가 올바르지 않습니다.");
        ByteArrayOutputStream output = new ByteArrayOutputStream((int) length);
        try (FileInputStream input = new FileInputStream(file)) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (output.size() + count > MAX_JSON_BYTES) throw new IOException("목소리 프로필이 너무 큽니다.");
                output.write(buffer, 0, count);
            }
        }
        JSONObject json = new JSONObject(output.toString(StandardCharsets.UTF_8.name()));
        if (json.getInt("schema_version") != SCHEMA_VERSION) throw new IOException("목소리 프로필 버전이 다릅니다.");
        if (!ENCODER_SHA256.equals(requiredString(json, "encoder_sha256"))) {
            throw new IOException("이 목소리 프로필은 다른 인코더로 만들어졌습니다.");
        }
        if (json.getInt("codebook_count") != CODEBOOKS || json.getInt("sample_rate") != AudioFiles.SAMPLE_RATE) {
            throw new IOException("목소리 프로필의 오디오 형식이 일치하지 않습니다.");
        }
        String id = requiredString(json, "id");
        if (!expectedId.equals(id)) throw new IOException("목소리 프로필의 식별자가 올바르지 않습니다.");
        String name = requiredString(json, "name");
        String transcript = requiredString(json, "transcript");
        validateText(name, transcript);
        Object timestamp = json.get("created_at_ms");
        if (!(timestamp instanceof Number)) throw new IOException("목소리 프로필 생성 시간이 올바르지 않습니다.");
        long createdAt = ((Number) timestamp).longValue();
        if (createdAt <= 0 || ((Number) timestamp).doubleValue() != (double) createdAt) {
            throw new IOException("목소리 프로필 생성 시간이 올바르지 않습니다.");
        }
        JSONArray frames = json.getJSONArray("codes");
        if (frames.length() < 1 || frames.length() > MAX_FRAMES) throw new IOException("참조 음성 프레임 수가 올바르지 않습니다.");
        long[][] codes = new long[frames.length()][CODEBOOKS];
        for (int i = 0; i < frames.length(); i++) {
            JSONArray frame = frames.getJSONArray(i);
            if (frame.length() != CODEBOOKS) throw new IOException("참조 음성 코드북 수가 올바르지 않습니다.");
            for (int j = 0; j < CODEBOOKS; j++) {
                Object value = frame.get(j);
                if (!(value instanceof Number)) throw new IOException("참조 음성 코드가 숫자가 아닙니다.");
                long code = ((Number) value).longValue();
                if (((Number) value).doubleValue() != (double) code || code < 0 || code >= CODEBOOK_SIZE) {
                    throw new IOException("참조 음성 코드가 정수 범위를 벗어났습니다.");
                }
                codes[i][j] = code;
            }
        }
        validateCodes(codes);
        return new Profile(id, name, transcript, codes, createdAt);
    }

    private static String requiredString(JSONObject json, String key) throws JSONException, IOException {
        Object value = json.get(key);
        if (!(value instanceof String)) throw new IOException("목소리 프로필의 " + key + " 값이 문자열이 아닙니다.");
        return (String) value;
    }

    private static JSONObject toJson(Profile profile) throws JSONException {
        JSONObject result = new JSONObject();
        result.put("schema_version", SCHEMA_VERSION);
        result.put("id", profile.id);
        result.put("name", profile.name);
        result.put("transcript", profile.transcript);
        result.put("created_at_ms", profile.createdAt);
        result.put("encoder_sha256", ENCODER_SHA256);
        result.put("codebook_count", CODEBOOKS);
        result.put("sample_rate", AudioFiles.SAMPLE_RATE);
        JSONArray frames = new JSONArray();
        for (long[] codes : profile.codes) {
            JSONArray frame = new JSONArray();
            for (long code : codes) frame.put(code);
            frames.put(frame);
        }
        result.put("codes", frames);
        return result;
    }

    private void ensureDirectory() throws IOException {
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("목소리 저장 폴더를 만들 수 없습니다.");
    }

    private static long[][] copyCodes(long[][] codes) {
        long[][] copy = new long[codes.length][];
        for (int i = 0; i < codes.length; i++) copy[i] = codes[i].clone();
        return copy;
    }
}
