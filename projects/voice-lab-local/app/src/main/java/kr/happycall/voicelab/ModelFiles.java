package kr.happycall.voicelab;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Downloads public, revision-pinned model files into this app's private storage.
 * This class only makes HTTPS GET requests. It never receives recordings or text.
 * Call isReady() and download() on a background thread: SHA-256 verification reads
 * the complete model once per ModelFiles instance, including on a cold start.
 *
 * The ready marker is a completion record, never a substitute for verification.
 * Verified files are cached only in memory, with size and modification time; a
 * fresh process verifies their cryptographic digests again. Interrupted transfers
 * retain .part files and resume only after a correctly matched Content-Range.
 *
 * This implementation is independently authored. Public file names, sizes and
 * digests come from the model repository's checksums.json at REVISION.
 */
public final class ModelFiles {
    public static final String REPOSITORY = "ASLP-lab/M5-TTS-50M-ONNX";
    public static final String REVISION = "6a009494173b36257c1dc8611625956de08b27f3";
    public static final String ENCODER_SHA256 =
            "ae0364957dd52df283e88baea8ea09d1f1f34b579cd53d2806b38290ebc03b57";
    public static final long ENCODER_BYTES = 190632314L;

    public interface Progress {
        void onProgress(String fileName, long downloadedBytes, long totalBytes);
    }

    private static final String BASE_URL = "https://huggingface.co/" + REPOSITORY
            + "/resolve/" + REVISION + "/";
    private static final String READY_NAME = "verified-model-v1.txt";
    private static final int BUFFER_BYTES = 128 * 1024;
    private static final long SPACE_MARGIN = 32L * 1024 * 1024;
    private static final Pattern RANGE = Pattern.compile("bytes (\\d+)-(\\d+)/(\\d+)");

    static final class Entry {
        final String name;
        final long bytes;
        final String sha256;

        Entry(String name, long bytes, String sha256) {
            this.name = name;
            this.bytes = bytes;
            this.sha256 = sha256;
        }
    }

    private static final Entry[] ENTRIES = {
        new Entry("manifest.json", 535L,
                "17818a7d9e695c3953cdb5b05302df103981c94815b937a4db5c553067901dcd"),
        new Entry("codec_identity.json", 91L,
                "295c4e2fe834b73c8a6523dde1bf316b2c8fb5784773f9e423a85e427c861d68"),
        new Entry("codec_cached.json", 3234L,
                "2098e7439145aec44b6ae334610c8e97ccc29521f153944eebcb84e4cb59ca2a"),
        new Entry("tokenizer.json", 17524745L,
                "c8e344fb99b05f0a3f8a126a137d6a21a4af73470548c1a4031c89935e67713d"),
        new Entry("audio_embeddings.npy", 67207296L,
                "5c0e175c1feae525d66931dd81d727cb4f244f70121504c5d014f250afc51551"),
        new Entry("text_embeddings.npy", 266223744L,
                "39c3849c8bbad6c94bb8e33784453d0af069335ac85da353419d7b41144afdb5"),
        new Entry("backbone.onnx", 121797179L,
                "103fc4f5ff86cd19d11d1e45126cf001996824e6db40ca3577c9e8c9a330b7df"),
        new Entry("depth_frame.onnx", 279994967L,
                "44e8be816445e4574007628cfbf5af6c088f5f5c0b37218d112c6b333d739b82"),
        new Entry("codec_encoder.onnx", ENCODER_BYTES, ENCODER_SHA256),
        new Entry("codec_decoder_cached.onnx", 456464460L,
                "8de33020e2add01361c05bf6ab6b9a0a2a11ba5a924deaa933e27b844e0a845d")
    };

    private static final class Verified {
        final long length;
        final long modified;
        final String digest;

        Verified(File file, String digest) {
            length = file.length();
            modified = file.lastModified();
            this.digest = digest;
        }

        boolean matches(File file, Entry entry) {
            return file.isFile() && length == entry.bytes && length == file.length()
                    && modified == file.lastModified() && digest.equals(entry.sha256);
        }
    }

    private final File directory;
    private final Map<String, Verified> verified = new HashMap<>();

    public ModelFiles(File appFilesDir) {
        if (appFilesDir == null) throw new IllegalArgumentException("appFilesDir");
        directory = new File(appFilesDir, "m5-50m-" + REVISION.substring(0, 12));
    }

    public File getDirectory() { return directory; }

    public long totalBytes() {
        long total = 0L;
        for (Entry entry : ENTRIES) total += entry.bytes;
        return total;
    }

    /** A missing or invalid ready marker cannot make an invalid model ready. */
    public synchronized boolean isReady() {
        try {
            for (Entry entry : ENTRIES) {
                File file = new File(directory, entry.name);
                if (!file.isFile() || file.length() != entry.bytes) {
                    removeReadyMarker();
                    return false;
                }
            }
            AtomicBoolean cancelled = new AtomicBoolean(false);
            for (Entry entry : ENTRIES) {
                if (!verify(new File(directory, entry.name), entry, cancelled)) {
                    removeReadyMarker();
                    return false;
                }
            }
            writeReadyMarker();
            return true;
        } catch (IOException | SecurityException failure) {
            return false;
        }
    }

    /**
     * Returns only after every file has the expected size and SHA-256.
     * Cancellation throws InterruptedIOException and keeps resumable partials.
     */
    public synchronized void download(AtomicBoolean cancelled, Progress progress)
            throws IOException {
        if (cancelled == null) throw new IllegalArgumentException("cancelled");
        checkCancelled(cancelled);
        if (!directory.isDirectory() && !directory.mkdirs()) {
            throw new IOException("모델 저장 폴더를 만들 수 없습니다.");
        }
        try (RandomAccessFile lockFile = new RandomAccessFile(
                new File(directory, ".download.lock"), "rw")) {
            FileLock lock;
            try {
                lock = lockFile.getChannel().tryLock();
            } catch (OverlappingFileLockException busy) {
                throw new IOException("모델 다운로드가 이미 진행 중입니다.");
            }
            if (lock == null) throw new IOException("모델 다운로드가 이미 진행 중입니다.");
            try {
                downloadLocked(cancelled, progress);
            } finally {
                lock.release();
            }
        }
    }

    private void downloadLocked(AtomicBoolean cancelled, Progress progress) throws IOException {
        removeReadyMarker();
        boolean[] present = new boolean[ENTRIES.length];
        long complete = 0L;
        long required = 0L;
        long total = totalBytes();
        for (int i = 0; i < ENTRIES.length; i++) {
            checkCancelled(cancelled);
            Entry entry = ENTRIES[i];
            report(progress, "검증 · " + entry.name, complete, total);
            File target = new File(directory, entry.name);
            present[i] = verify(target, entry, cancelled);
            if (present[i]) {
                complete += entry.bytes;
                continue;
            }
            // An incomplete final file is never exposed to the inference engine.
            if (target.exists() && !target.delete()) {
                throw new IOException("손상된 모델 파일을 교체할 수 없습니다: " + entry.name);
            }
            File part = new File(directory, entry.name + ".part");
            if (part.exists() && (!part.isFile() || part.length() > entry.bytes)) {
                deletePart(part, entry.name);
            }
            required += entry.bytes - (part.isFile() ? part.length() : 0L);
        }
        if (required > 0L && directory.getUsableSpace() < required + SPACE_MARGIN) {
            long mib = (required + SPACE_MARGIN + 1024 * 1024 - 1) / (1024 * 1024);
            throw new IOException("모델을 저장하려면 약 " + mib + " MiB의 여유 공간이 필요합니다.");
        }
        report(progress, "다운로드 준비", complete, total);
        for (int i = 0; i < ENTRIES.length; i++) {
            if (present[i]) continue;
            checkCancelled(cancelled);
            Entry entry = ENTRIES[i];
            File part = new File(directory, entry.name + ".part");
            if (part.isFile() && part.length() == entry.bytes
                    && !verify(part, entry, cancelled)) {
                deletePart(part, entry.name);
            }
            if (!part.isFile() || part.length() != entry.bytes) {
                transfer(entry, part, complete, total, cancelled, progress);
            }
            checkCancelled(cancelled);
            report(progress, "검증 · " + entry.name, complete + entry.bytes, total);
            if (!verify(part, entry, cancelled)) {
                deletePart(part, entry.name);
                throw new IOException("파일 검증에 실패했습니다. 다운로드를 다시 눌러 주세요: "
                        + entry.name);
            }
            File target = new File(directory, entry.name);
            moveAtomically(part, target);
            verified.remove(part.getAbsolutePath());
            verified.put(target.getAbsolutePath(), new Verified(target, entry.sha256));
            complete += entry.bytes;
            report(progress, entry.name, complete, total);
        }
        checkCancelled(cancelled);
        // Recheck metadata fingerprints after all transfers before committing readiness.
        for (Entry entry : ENTRIES) {
            if (!verify(new File(directory, entry.name), entry, cancelled)) {
                throw new IOException("모델 검증 중 파일이 변경되었습니다: " + entry.name);
            }
        }
        writeReadyMarker();
        report(progress, "모델 준비 완료", total, total);
    }

    private void transfer(Entry entry, File part, long complete, long total,
                          AtomicBoolean cancelled, Progress progress) throws IOException {
        long offset = part.isFile() ? part.length() : 0L;
        boolean retriedRange = false;
        while (offset < entry.bytes) {
            checkCancelled(cancelled);
            HttpURLConnection connection = openConnection(new URL(BASE_URL + entry.name),
                    offset, cancelled);
            try {
                int status = connection.getResponseCode();
                if (status == 416 && offset > 0L && !retriedRange) {
                    deletePart(part, entry.name);
                    offset = 0L;
                    retriedRange = true;
                    continue;
                }
                if (status != HttpURLConnection.HTTP_OK
                        && status != HttpURLConnection.HTTP_PARTIAL) {
                    throw new IOException("모델 서버 응답 오류 " + status + ": " + entry.name);
                }
                String encoding = connection.getHeaderField("Content-Encoding");
                if (encoding != null && !encoding.isEmpty()
                        && !"identity".equalsIgnoreCase(encoding)) {
                    throw new IOException("모델 서버가 지원하지 않는 압축 형식을 보냈습니다.");
                }
                long responseEnd;
                if (status == HttpURLConnection.HTTP_PARTIAL) {
                    long[] range = parseRange(connection.getHeaderField("Content-Range"),
                            offset, entry.bytes);
                    responseEnd = range[1] + 1L;
                } else {
                    // Server ignored Range: replace the partial instead of appending.
                    offset = 0L;
                    responseEnd = entry.bytes;
                }
                long contentLength = connection.getContentLengthLong();
                if (contentLength >= 0L && contentLength != responseEnd - offset) {
                    throw new IOException("모델 응답 크기가 예상과 다릅니다: " + entry.name);
                }
                checkCancelled(cancelled);
                long lastProgress = 0L;
                try (InputStream input = new BufferedInputStream(connection.getInputStream());
                     FileOutputStream output = new FileOutputStream(part, offset != 0L)) {
                    byte[] buffer = new byte[BUFFER_BYTES];
                    int count;
                    report(progress, entry.name, complete + offset, total);
                    while ((count = input.read(buffer)) != -1) {
                        checkCancelled(cancelled);
                        if (offset + count > responseEnd) {
                            throw new IOException("모델 응답이 예상 크기를 초과했습니다: " + entry.name);
                        }
                        output.write(buffer, 0, count);
                        offset += count;
                        long now = System.nanoTime();
                        if (now - lastProgress >= 100_000_000L) {
                            report(progress, entry.name, complete + offset, total);
                            lastProgress = now;
                        }
                    }
                    output.getFD().sync();
                }
                if (offset != responseEnd) {
                    throw new IOException("다운로드가 끊겼습니다. 다시 누르면 이어받습니다: " + entry.name);
                }
                report(progress, entry.name, complete + offset, total);
            } finally {
                connection.disconnect();
            }
        }
    }

    private static HttpURLConnection openConnection(URL start, long offset,
                                                   AtomicBoolean cancelled) throws IOException {
        URL current = start;
        for (int redirects = 0; redirects <= 8; redirects++) {
            checkCancelled(cancelled);
            validateDownloadUrl(current);
            HttpURLConnection connection = (HttpURLConnection) current.openConnection();
            connection.setRequestMethod("GET");
            connection.setDoOutput(false);
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(20_000);
            connection.setReadTimeout(20_000);
            connection.setRequestProperty("Accept-Encoding", "identity");
            connection.setRequestProperty("User-Agent", "HappyCallVoiceLab/0.1 Android");
            if (offset > 0L) connection.setRequestProperty("Range", "bytes=" + offset + "-");
            int status;
            try {
                status = connection.getResponseCode();
            } catch (IOException failure) {
                connection.disconnect();
                checkCancelled(cancelled);
                throw failure;
            }
            if (status != 301 && status != 302 && status != 303 && status != 307 && status != 308) {
                return connection;
            }
            String location = connection.getHeaderField("Location");
            connection.disconnect();
            if (location == null || location.isEmpty()) {
                throw new IOException("모델 서버의 다운로드 주소가 비어 있습니다.");
            }
            current = new URL(current, location);
        }
        throw new IOException("모델 서버의 주소 이동 횟수가 너무 많습니다.");
    }

    static void validateDownloadUrl(URL url) throws IOException {
        if (!"https".equalsIgnoreCase(url.getProtocol()) || url.getUserInfo() != null
                || (url.getPort() != -1 && url.getPort() != 443)) {
            throw new IOException("안전하지 않은 모델 다운로드 주소입니다.");
        }
        String host = url.getHost().toLowerCase(Locale.ROOT);
        // Hugging Face uses changing signed CDN hosts. Match domain boundaries,
        // not a single temporary hostname, and never allow arbitrary origins.
        String[] domains = {"huggingface.co", "hf.co", "cloudfront.net", "amazonaws.com"};
        for (String domain : domains) {
            if (host.equals(domain) || host.endsWith("." + domain)) return;
        }
        throw new IOException("허용되지 않은 모델 다운로드 서버입니다.");
    }

    static long[] parseRange(String header, long requested, long expectedTotal)
            throws IOException {
        Matcher matcher = RANGE.matcher(header == null ? "" : header.trim());
        if (!matcher.matches()) throw new IOException("이어받기 응답 범위가 올바르지 않습니다.");
        try {
            long start = Long.parseLong(matcher.group(1));
            long end = Long.parseLong(matcher.group(2));
            long total = Long.parseLong(matcher.group(3));
            if (start != requested || total != expectedTotal || end < start || end >= total) {
                throw new IOException("이어받기 응답이 요청한 파일 범위와 다릅니다.");
            }
            return new long[]{start, end, total};
        } catch (NumberFormatException invalid) {
            throw new IOException("이어받기 응답 범위가 너무 큽니다.", invalid);
        }
    }

    private boolean verify(File file, Entry entry, AtomicBoolean cancelled) throws IOException {
        checkCancelled(cancelled);
        String key = file.getAbsolutePath();
        Verified previous = verified.get(key);
        if (previous != null && previous.matches(file, entry)) return true;
        verified.remove(key);
        if (!file.isFile() || file.length() != entry.bytes) return false;
        long modified = file.lastModified();
        String digest = sha256(file, cancelled);
        if (file.length() != entry.bytes || file.lastModified() != modified
                || !entry.sha256.equals(digest)) return false;
        verified.put(key, new Verified(file, digest));
        return true;
    }

    static String sha256(File file, AtomicBoolean cancelled) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IOException("SHA-256 검증을 사용할 수 없습니다.", unavailable);
        }
        try (InputStream input = new BufferedInputStream(new FileInputStream(file))) {
            byte[] buffer = new byte[BUFFER_BYTES];
            int count;
            while ((count = input.read(buffer)) != -1) {
                checkCancelled(cancelled);
                digest.update(buffer, 0, count);
            }
        }
        checkCancelled(cancelled);
        byte[] hash = digest.digest();
        StringBuilder hex = new StringBuilder(64);
        for (byte value : hash) hex.append(String.format(Locale.ROOT, "%02x", value & 255));
        return hex.toString();
    }

    private void writeReadyMarker() throws IOException {
        StringBuilder record = new StringBuilder("happycall-voice-lab-model-v1\n");
        record.append("repository=").append(REPOSITORY).append('\n');
        record.append("revision=").append(REVISION).append('\n');
        for (Entry entry : ENTRIES) {
            record.append(entry.name).append(' ').append(entry.bytes).append(' ')
                    .append(entry.sha256).append('\n');
        }
        File temporary = new File(directory, READY_NAME + ".part");
        try (FileOutputStream output = new FileOutputStream(temporary)) {
            output.write(record.toString().getBytes(StandardCharsets.UTF_8));
            output.getFD().sync();
        }
        moveAtomically(temporary, new File(directory, READY_NAME));
    }

    private void removeReadyMarker() throws IOException {
        File marker = new File(directory, READY_NAME);
        if (marker.exists() && !marker.delete()) {
            throw new IOException("기존 모델 준비 기록을 갱신할 수 없습니다.");
        }
    }

    private void deletePart(File part, String name) throws IOException {
        verified.remove(part.getAbsolutePath());
        if (part.exists() && !part.delete()) {
            throw new IOException("불완전한 모델 파일을 지울 수 없습니다: " + name);
        }
    }

    static void moveAtomically(File source, File target) throws IOException {
        Files.move(source.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING);
    }

    private static void checkCancelled(AtomicBoolean cancelled) throws InterruptedIOException {
        if (cancelled.get() || Thread.currentThread().isInterrupted()) {
            throw new InterruptedIOException("다운로드를 중지했습니다. 다시 누르면 이어받습니다.");
        }
    }

    private static void report(Progress progress, String fileName, long bytes, long total) {
        if (progress != null) progress.onProgress(fileName, bytes, total);
    }
}
