import java.io.*;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;

public class OutputBench {
    static final int ROWS = 240000;
    static final int BATCH = 800;
    static volatile long sink;
    final String[][] data = new String[16 * BATCH][];
    final byte[][] frames = new byte[16][];
    final byte[][] expected = new byte[16][];
    final byte[] buffer = new byte[1024 * 1024];
    final StringBuilder text = new StringBuilder();
    final DataInputStream in;
    final DataOutputStream out;
    long rust;

    OutputBench(Process worker, boolean stress) throws IOException {
        in = new DataInputStream(new BufferedInputStream(worker.getInputStream()));
        out = new DataOutputStream(new BufferedOutputStream(worker.getOutputStream()));
        for (int i = 0; i < data.length; i++) {
            String note = stress ? "José, \"ventas\"\r\n東京 " + i + " 💡" : "Office " + i;
            data[i] = new String[]{Integer.toString(i), "C" + i, "Alex", "Reyes", note,
                "Monterrey", "MX", "123456", stress && i%3 == 0 ? null : "",
                "client" + i + "@example.com", "2026-12-18", stress ? note + note : "site.net"};
        }
        for (int k = 0; k < frames.length; k++) {
            frames[k] = pack(k);
            expected[k] = direct(k);
            int n = encoded(frames[k]);
            if (!Arrays.equals(expected[k], Arrays.copyOf(buffer, n))) throw new AssertionError();
            n = exchange(frames[k]);
            if (!Arrays.equals(expected[k], Arrays.copyOf(buffer, n))) throw new AssertionError();
        }
    }

    byte[] direct(int k) {
        text.setLength(0);
        for (int i = k * BATCH; i < (k+1)*BATCH; i++) {
            String[] row = data[i];
            for (int j = 0; j < row.length; j++) {
                String value = row[j];
                if (value != null) {
                    text.append('"');
                    int from = 0;
                    for (int q = value.indexOf('"'); q >= 0; q = value.indexOf('"', from)) {
                        text.append(value, from, q + 1).append('"');
                        from = q + 1;
                    }
                    text.append(value, from, value.length());
                    text.append('"');
                }
                text.append(j == 11 ? '\n' : ',');
            }
        }
        return text.toString().getBytes(UTF_8);
    }

    byte[] pack(int k) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(256 * 1024);
        DataOutputStream stream = new DataOutputStream(bytes);
        for (int i = k * BATCH; i < (k+1)*BATCH; i++) {
            for (String value : data[i]) {
                if (value == null) stream.writeInt(-1);
                else {
                    byte[] b = value.getBytes(UTF_8);
                    stream.writeInt(b.length);
                    stream.write(b);
                }
            }
        }
        return bytes.toByteArray();
    }

    int encoded(byte[] frame) {
        int p = 0, n = 0, col = 0;
        while (p < frame.length) {
            int len = frame[p++] << 24 | (frame[p++] & 255) << 16 |
                    (frame[p++] & 255) << 8 | (frame[p++] & 255);
            if (len >= 0) {
                buffer[n++] = '"';
                for (int j = 0; j < len; j++) {
                    byte b = frame[p++];
                    if (b == '"') buffer[n++] = b;
                    buffer[n++] = b;
                }
                buffer[n++] = '"';
            }
            col = (col+1)%12;
            buffer[n++] = (byte)(col == 0 ? '\n' : ',');
        }
        return n;
    }

    int exchange(byte[] frame) throws IOException {
        out.writeInt(frame.length);
        out.write(frame);
        out.flush();
        rust += in.readLong();
        int n = in.readInt();
        in.readFully(buffer, 0, n);
        return n;
    }

    void run(int mode, int round, String profile) throws IOException {
        rust = 0;
        long bytes = 0;
        long start = System.nanoTime();
        for (int b = 0; b < ROWS/BATCH; b++) {
            int k = b%16;
            int n;
            switch (mode) {
                case 0: n = direct(k).length; break;
                case 1: n = encoded(frames[k]); break;
                case 2: n = exchange(frames[k]); break;
                default: n = exchange(pack(k));
            }
            if (n != expected[k].length) throw new AssertionError();
            bytes += n;
        }
        long ns = System.nanoTime() - start;
        sink = bytes;
        if (round > 0) System.out.println(profile + "," + round + "," +
                new String[]{"java_direct","java_encoded","rust_pipe","rust_full"}[mode] +
                "," + ROWS + "," + BATCH + "," + bytes + "," + ns + "," + rust);
    }

    public static void main(String[] args) throws Exception {
        Process worker = new ProcessBuilder(args[0]).redirectError(ProcessBuilder.Redirect.INHERIT).start();
        try {
            System.out.println("profile,round,mode,rows,batch,bytes,total_ns,rust_ns");
            for (String profile : new String[]{"simple","escaped"}) {
                OutputBench bench = new OutputBench(worker, profile.equals("escaped"));
                for (int r = -1; r <= 8; r++)
                    for (int m = 0; m < 4; m++) bench.run((m+r+4)%4,r,profile);
            }
            new DataOutputStream(worker.getOutputStream()).writeInt(0);
            worker.getOutputStream().flush();
            if (worker.waitFor() != 0) throw new AssertionError();
        } finally { worker.destroy(); }
    }
}
