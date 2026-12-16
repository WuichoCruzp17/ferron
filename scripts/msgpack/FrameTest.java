package ferron;

import java.io.*;

public class FrameTest {
    private static void reject(int magic, int length, byte... data) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream output = new DataOutputStream(bytes);
        output.writeInt(magic);
        output.writeInt(length);
        output.write(data);
        try {
            new MessagePackClient().open(new ByteArrayInputStream(bytes.toByteArray())).next();
            throw new AssertionError("Invalid frame accepted");
        } catch (IOException expected) {
            // No dispatcher can run until the client has validated the frame.
        }
    }

    public static void main(String[] args) throws IOException {
        int v1 = 0x464d5031;
        reject(v1 + 1, 1, (byte) 0x80);
        reject(v1, 0);
        reject(v1, -1);
        reject(v1, 64 * 1024 * 1024 + 1);
        reject(v1, 3, (byte) 0x80);
        reject(v1, 2, (byte) 0x80, (byte) 0x80);
        System.out.println("Invalid frames rejected");
    }
}
