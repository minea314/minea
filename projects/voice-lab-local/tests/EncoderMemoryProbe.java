package kr.happycall.voicelab;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.LongBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Collections;

/** Isolated host measurement of the exact public reference encoder. No synthesis is loaded. */
public final class EncoderMemoryProbe {
    private static void point(String stage) throws Exception {
        String rss = Files.readAllLines(Path.of("/proc/self/status")).stream().filter(s -> s.startsWith("VmRSS:")).findFirst().orElse("VmRSS unavailable");
        System.out.println(stage + " " + rss); System.out.flush();
    }
    public static void main(String[] args) throws Exception {
        Path model = Path.of(args[0]), reference = Path.of(args[1]);
        double seconds = Double.parseDouble(args[2]);
        String mode = args.length > 3 ? args[3] : "baseline";
        int count = (int) Math.round(24000 * seconds);
        byte[] source = Files.readAllBytes(reference);
        FloatBuffer sourcePcm = ByteBuffer.wrap(source).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer();
        FloatBuffer input = ByteBuffer.allocateDirect(count * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        for (int i = 0; i < count; i++) input.put(sourcePcm.get(i % sourcePcm.capacity()));
        input.rewind();
        OrtEnvironment environment = OrtEnvironment.getEnvironment(); environment.setTelemetry(false);
        point("before_session");
        long started = System.nanoTime();
        try (OrtSession.SessionOptions options = new OrtSession.SessionOptions()) {
            options.setIntraOpNumThreads(mode.equals("baseline") ? 4 : 1);
            options.setInterOpNumThreads(1);
            options.setOptimizationLevel(mode.equals("baseline") ? OrtSession.SessionOptions.OptLevel.ALL_OPT : OrtSession.SessionOptions.OptLevel.BASIC_OPT);
            options.setCPUArenaAllocator(false);
            options.addConfigEntry("session.intra_op.allow_spinning", "0");
            options.addConfigEntry("session.inter_op.allow_spinning", "0");
            if (!mode.equals("baseline")) {
                options.setMemoryPatternOptimization(false);
                options.addConfigEntry("session.disable_prepacking", "1");
            }
            try (OrtSession encoder = environment.createSession(model.toString(), options)) {
                point("after_session");
                try (OnnxTensor tensor = OnnxTensor.createTensor(environment, input, new long[]{1, count});
                     OrtSession.Result output = encoder.run(Collections.singletonMap("audio", tensor))) {
                    point("after_run");
                    LongBuffer codes = ((OnnxTensor) output.get(0)).getLongBuffer();
                    MessageDigest digest = MessageDigest.getInstance("SHA-256");
                    while (codes.hasRemaining()) { long code = codes.get(); if (code < 0 || code > 2047) throw new AssertionError("invalid code"); for (int shift=0;shift<64;shift+=8) digest.update((byte)(code >>> shift)); }
                    StringBuilder hash = new StringBuilder(); for (byte b:digest.digest()) hash.append(String.format("%02x", b & 255));
                    long[] shape=((OnnxTensor)output.get(0)).getInfo().getShape();
                    System.out.println("RESULT seconds="+seconds+" mode="+mode+" frames="+shape[2]+" codes_sha256="+hash+" elapsed_seconds="+((System.nanoTime()-started)/1e9));
                }
            }
        }
        point("after_close");
    }
}
