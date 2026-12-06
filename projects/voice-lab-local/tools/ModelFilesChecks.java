package kr.happycall.voicelab;

import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;

/** Dependency-free checks for the download trust boundary; optional tiny live GET. */
public final class ModelFilesChecks {
    private static int checked;

    public static void main(String[] args) throws Exception {
        File scratch = Files.createTempDirectory("voice-lab-download-check-").toFile();
        try {
            ModelFiles files = new ModelFiles(scratch);
            check(files.totalBytes() == 1399848565L, "pinned catalog byte total");
            check(!files.isReady(), "new installation is not ready");
            files.getDirectory().mkdirs();
            Files.write(new File(files.getDirectory(), "verified-model-v1.txt").toPath(),
                    "forged ready marker".getBytes(StandardCharsets.UTF_8));
            check(!files.isReady(), "ready marker cannot bypass missing files");

            ModelFiles.validateDownloadUrl(new URL("https://huggingface.co/a"));
            ModelFiles.validateDownloadUrl(new URL("https://cas-bridge.xethub.hf.co/a?X-Amz-Signature=x"));
            ModelFiles.validateDownloadUrl(new URL("https://cdn-lfs-us-1.hf.co/a"));
            ModelFiles.validateDownloadUrl(new URL("https://example.s3.amazonaws.com/a"));
            checked += 4;
            expectIo(() -> ModelFiles.validateDownloadUrl(new URL("http://huggingface.co/a")));
            expectIo(() -> ModelFiles.validateDownloadUrl(new URL("https://huggingface.co.evil.test/a")));
            expectIo(() -> ModelFiles.validateDownloadUrl(new URL("https://evil-hf.co/a")));
            expectIo(() -> ModelFiles.validateDownloadUrl(new URL("https://user:pass@hf.co/a")));
            expectIo(() -> ModelFiles.validateDownloadUrl(new URL("https://hf.co:8443/a")));

            check(Arrays.equals(ModelFiles.parseRange("bytes 23-90/91", 23L, 91L),
                    new long[]{23L, 90L, 91L}), "correct resumed range");
            expectIo(() -> ModelFiles.parseRange("bytes 0-90/91", 23L, 91L));
            expectIo(() -> ModelFiles.parseRange("bytes 23-90/92", 23L, 91L));
            expectIo(() -> ModelFiles.parseRange("bytes 23-91/91", 23L, 91L));
            expectIo(() -> ModelFiles.parseRange("bytes 23-22/91", 23L, 91L));
            expectIo(() -> ModelFiles.parseRange("bytes 23-90/*", 23L, 91L));
            expectIo(() -> ModelFiles.parseRange("bytes 23-9999999999999999999999999/91", 23L, 91L));

            File content = new File(scratch, "digest-fixture");
            Files.write(content.toPath(), "abc".getBytes(StandardCharsets.UTF_8));
            String abcHash = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
            check(abcHash.equals(ModelFiles.sha256(content, new AtomicBoolean())), "SHA-256 known answer");
            try {
                ModelFiles.sha256(content, new AtomicBoolean(true));
                throw new AssertionError("cancel must interrupt hashing");
            } catch (InterruptedIOException expected) { checked++; }
            try {
                files.download(new AtomicBoolean(true), null);
                throw new AssertionError("cancel must prevent network operation");
            } catch (InterruptedIOException expected) { checked++; }

            Method verify = ModelFiles.class.getDeclaredMethod("verify", File.class,
                    ModelFiles.Entry.class, AtomicBoolean.class);
            verify.setAccessible(true);
            ModelFiles.Entry entry = new ModelFiles.Entry("digest-fixture", 3L, abcHash);
            check((Boolean) invoke(verify, files, content, entry, new AtomicBoolean()),
                    "correct content validates");
            long priorModified = content.lastModified();
            Files.write(content.toPath(), "abx".getBytes(StandardCharsets.UTF_8));
            content.setLastModified(priorModified);
            check(!(Boolean) invoke(verify, new ModelFiles(scratch), content, entry,
                    new AtomicBoolean()), "cold validation rejects same-size tampering with preserved mtime");

            File from = new File(scratch, "atomic.part");
            File to = new File(scratch, "atomic.done");
            Files.write(from.toPath(), new byte[]{1, 2, 3});
            Files.write(to.toPath(), new byte[]{9});
            ModelFiles.moveAtomically(from, to);
            check(!from.exists() && Arrays.equals(Files.readAllBytes(to.toPath()), new byte[]{1, 2, 3}),
                    "atomic replace promotes complete file");

            if (args.length != 0 && "--network".equals(args[0])) {
                String identity = "{\n  \"encoder_sha256\": \"" + ModelFiles.ENCODER_SHA256 + "\"\n}\n";
                byte[] identityBytes = identity.getBytes(StandardCharsets.UTF_8);
                ModelFiles.Entry official = new ModelFiles.Entry("codec_identity.json", 91L,
                        "295c4e2fe834b73c8a6523dde1bf316b2c8fb5784773f9e423a85e427c861d68");
                File part = new File(scratch, "official.part");
                Files.write(part.toPath(), Arrays.copyOf(identityBytes, 23));
                Method transfer = ModelFiles.class.getDeclaredMethod("transfer", ModelFiles.Entry.class,
                        File.class, long.class, long.class, AtomicBoolean.class, ModelFiles.Progress.class);
                transfer.setAccessible(true);
                invoke(transfer, files, official, part, 0L, 91L, new AtomicBoolean(), null);
                check(Arrays.equals(Files.readAllBytes(part.toPath()), identityBytes),
                        "live HTTPS range-or-restart yields exact official bytes");
                check(official.sha256.equals(ModelFiles.sha256(part, new AtomicBoolean())),
                        "live official identity SHA-256 matches catalog");
            }
            System.out.println("PASS: " + checked + " download validation checks");
        } finally {
            delete(scratch);
        }
    }

    private static Object invoke(Method method, Object object, Object... args) throws Exception {
        try { return method.invoke(object, args); }
        catch (InvocationTargetException wrapped) {
            if (wrapped.getCause() instanceof Exception) throw (Exception) wrapped.getCause();
            throw wrapped;
        }
    }

    private static void check(boolean result, String message) {
        if (!result) throw new AssertionError(message);
        checked++;
    }

    private interface IoAction { void run() throws Exception; }

    private static void expectIo(IoAction action) throws Exception {
        try { action.run(); }
        catch (IOException expected) { checked++; return; }
        throw new AssertionError("expected rejection");
    }

    private static void delete(File file) {
        File[] children = file.listFiles();
        if (children != null) for (File child : children) delete(child);
        file.delete();
    }
}
