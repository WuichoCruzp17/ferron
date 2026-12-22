package ferron;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import org.junit.jupiter.api.Test;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class BatchSessionTest {
    private static final String REPORT = "{\"report\":{\"status\":\"COMPLETED\"}}\n";
    private static final String WORK = "{\"work\":{\"chunkId\":\"c1\",\"sequence\":1,"
            + "\"action\":\"API\",\"items\":[{\"payload\":{\"id\":7}}]}}\n";

    private static final class FakeProcess extends Process {
        final ByteArrayInputStream input;
        final ByteArrayOutputStream output = new ByteArrayOutputStream();
        boolean waited;
        boolean destroyed;
        int exit;

        FakeProcess(String responses) {
            input = new ByteArrayInputStream(responses.getBytes(UTF_8));
        }

        @Override public InputStream getInputStream() { return input; }
        @Override public OutputStream getOutputStream() { return output; }
        @Override public InputStream getErrorStream() { return new ByteArrayInputStream(new byte[0]); }
        @Override public int waitFor() { waited = true; return exit; }
        @Override public int exitValue() {
            if (!waited && !destroyed) throw new IllegalThreadStateException();
            return exit;
        }
        @Override public void destroy() { destroyed = true; }

        BatchSession.Connection open() throws IOException {
            return LocalWorker.connect(this, p -> assertSame(this, p), JsonLines::open);
        }

        String[] requests() {
            return new String(output.toByteArray(), UTF_8).split("\n");
        }
    }

    @Test void deliversOneBatchAndWaitsForSuccessfulExit() throws Exception {
        FakeProcess process = new FakeProcess(WORK + REPORT);
        JsonObject report = BatchSession.execute(new JsonObject(), chunk -> {
            assertEquals(1, process.requests().length);
            assertEquals(7, chunk.items().get(0).getAsJsonObject()
                    .getAsJsonObject("payload").get("id").getAsInt());
            return 1;
        }, new BatchRows(false, false), process::open);
        assertEquals("COMPLETED", report.get("status").getAsString());
        assertTrue(process.waited);
        assertFalse(process.destroyed);
        String[] messages = process.requests();
        assertEquals(2, messages.length);
        assertEquals(1, JsonParser.parseString(messages[0]).getAsJsonObject().get("version").getAsInt());
        assertEquals(JsonParser.parseString("{\"chunkId\":\"c1\",\"started\":true,"
                + "\"succeeded\":true,\"resultCount\":1}"), JsonParser.parseString(messages[1]));
    }

    @Test void invalidOptionsFailBeforeLaunch() {
        JsonObject options = new JsonObject();
        options.addProperty("concurrency", 2);
        assertThrows(IllegalArgumentException.class, () -> BatchSession.execute(options, chunk -> 0,
                new BatchRows(false, false), () -> { throw new AssertionError("started"); }));
    }

    @Test void invalidPositionalHeaderStopsBeforeDispatch() {
        FakeProcess process = new FakeProcess("{\"positionalV1\":[[\"other\",\"integer\"]]}\n" + REPORT);
        JsonObject config = JsonParser.parseString("{\"schema\":{\"columns\":["
                + "{\"propertyName\":\"id\",\"dataType\":\"integer\"}]}}").getAsJsonObject();
        assertThrows(IOException.class, () -> BatchSession.execute(config,
                chunk -> { throw new AssertionError("dispatched"); },
                new BatchRows(true, false), process::open));
        assertTrue(process.destroyed);
        assertEquals(1, process.requests().length);
    }

    @Test void unsuccessfulExitInvalidatesReport() {
        FakeProcess process = new FakeProcess(REPORT);
        process.exit = 1;
        assertThrows(IOException.class, () -> BatchSession.execute(new JsonObject(), chunk -> 0,
                new BatchRows(false, false), process::open));
        assertTrue(process.waited);
    }

    @Test void interruptedDispatchDoesNotSendAcknowledgement() {
        FakeProcess process = new FakeProcess(WORK);
        assertThrows(InterruptedException.class, () -> BatchSession.execute(new JsonObject(),
                chunk -> { throw new InterruptedException(); }, new BatchRows(false, false), process::open));
        assertTrue(process.destroyed);
        assertEquals(1, process.requests().length);
    }

    @Test void decoderSetupFailureTerminatesProcess() {
        FakeProcess process = new FakeProcess("");
        assertThrows(IOException.class, () -> LocalWorker.connect(process, p -> {},
                stream -> { throw new IOException("bad frame"); }));
        assertTrue(process.destroyed);
    }
}
