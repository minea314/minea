package kr.happycall.voicelab;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Read-only C-order float32 matrix access, without loading the matrix into the Java heap. */
public final class NpyEmbeddings implements Closeable {
    public final int rows, columns;
    private final RandomAccessFile file;
    private final FileChannel channel;
    private FloatBuffer data;

    public NpyEmbeddings(File source) throws IOException {
        file = new RandomAccessFile(source, "r");
        channel = file.getChannel();
        try {
            byte[] magic = new byte[6]; file.readFully(magic);
            if (magic[0] != (byte) 0x93 || !"NUMPY".equals(new String(magic, 1, 5, StandardCharsets.US_ASCII))) throw new IOException("NPY 파일 형식이 아닙니다.");
            int major = file.readUnsignedByte(); file.readUnsignedByte();
            int headerSize;
            if (major == 1) headerSize = file.readUnsignedByte() | (file.readUnsignedByte() << 8);
            else if (major == 2 || major == 3) headerSize = Integer.reverseBytes(file.readInt());
            else throw new IOException("지원하지 않는 NPY 버전입니다.");
            if (headerSize <= 0 || headerSize > 65536) throw new IOException("NPY 헤더 크기가 잘못되었습니다.");
            byte[] bytes = new byte[headerSize]; file.readFully(bytes);
            String header = new String(bytes, StandardCharsets.UTF_8);
            if (!Pattern.compile("['\"]descr['\"]\\s*:\\s*['\"]<f4['\"]").matcher(header).find() || !Pattern.compile("['\"]fortran_order['\"]\\s*:\\s*False").matcher(header).find()) throw new IOException("임베딩은 C 순서의 little-endian float32여야 합니다.");
            Matcher shape = Pattern.compile("['\"]shape['\"]\\s*:\\s*\\(\\s*(\\d+)\\s*,\\s*(\\d+)\\s*,?\\s*\\)").matcher(header);
            if (!shape.find()) throw new IOException("임베딩 행렬 차원을 읽을 수 없습니다.");
            rows = Integer.parseInt(shape.group(1)); columns = Integer.parseInt(shape.group(2));
            long size = Math.multiplyExact(Math.multiplyExact((long) rows, columns), 4L);
            long offset = file.getFilePointer();
            if (rows <= 0 || columns <= 0 || size > Integer.MAX_VALUE || source.length() != offset + size) throw new IOException("임베딩 파일 크기가 일치하지 않습니다.");
            ByteBuffer mapped = channel.map(FileChannel.MapMode.READ_ONLY, offset, size).order(ByteOrder.LITTLE_ENDIAN);
            data = mapped.asFloatBuffer();
        } catch (Exception e) {
            try { file.close(); } catch (IOException ignored) { }
            if (e instanceof IOException) throw (IOException) e;
            throw new IOException("임베딩을 읽을 수 없습니다.", e);
        }
    }

    public void appendRow(int row, FloatBuffer destination) throws IOException {
        check(row);
        FloatBuffer view = data.duplicate();
        view.position(row * columns); view.limit((row + 1) * columns);
        destination.put(view);
    }

    public void addRow(int row, float[] sum) throws IOException {
        check(row);
        if (sum.length != columns) throw new IOException("임베딩 합산 차원이 다릅니다.");
        int start = row * columns;
        for (int column = 0; column < columns; column++) sum[column] += data.get(start + column);
    }

    private void check(int row) throws IOException {
        if (data == null) throw new IOException("임베딩이 닫혔습니다.");
        if (row < 0 || row >= rows) throw new IOException("임베딩 토큰 번호가 범위를 벗어났습니다.");
    }

    @Override public void close() throws IOException { data = null; file.close(); }
}
