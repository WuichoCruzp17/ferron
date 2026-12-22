package ferron;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FerronTest {
    private static Ferron.Chunk chunk(String action) {
        return new Ferron.Chunk("chunk-1", 1, action, new JsonArray());
    }

    @Test void configurationIsAnIndependentCopy() {
        JsonObject input = new JsonObject();
        input.add("schema", new JsonObject());
        JsonObject config = Ferron.configuration(input);
        assertEquals(1, config.get("version").getAsInt());
        assertEquals(1, config.get("concurrency").getAsInt());
        assertEquals("FAIL_FAST", config.get("errorPolicy").getAsString());
        assertEquals(0, config.getAsJsonArray("rules").size());
        config.getAsJsonObject("schema").addProperty("entityName", "changed");
        assertEquals("{\"schema\":{}}", input.toString());
    }

    @Test void rejectsUnsupportedConcurrency() {
        JsonObject input = new JsonObject();
        input.addProperty("concurrency", 2);
        assertThrows(IllegalArgumentException.class, () -> Ferron.configuration(input));
    }

    @Test void acknowledgementsDistinguishApiFromMutations() throws Exception {
        for (String action : new String[]{"INSERT", "UPDATE", "UPSERT", "API"}) {
            JsonObject reply = Ferron.complete(chunk(action), batch -> 3);
            assertEquals("chunk-1", reply.get("chunkId").getAsString());
            assertTrue(reply.get("started").getAsBoolean());
            assertTrue(reply.get("succeeded").getAsBoolean());
            boolean api = action.equals("API");
            assertEquals(3, reply.get(api ? "resultCount" : "affectedRows").getAsLong());
            assertFalse(reply.has(api ? "affectedRows" : "resultCount"));
        }
    }

    @Test void failuresNeverAcknowledgeSuccess() throws Exception {
        for (Ferron.Dispatcher dispatcher : new Ferron.Dispatcher[]{
                batch -> -1, batch -> { throw new IOException("synthetic failure"); }}) {
            JsonObject reply = Ferron.complete(chunk("INSERT"), dispatcher);
            assertTrue(reply.get("started").getAsBoolean());
            assertFalse(reply.get("succeeded").getAsBoolean());
            assertEquals("JAVA_DISPATCH_ERROR", reply.getAsJsonObject("error").get("code").getAsString());
            assertFalse(reply.has("affectedRows"));
        }
    }

    @Test void interruptionsPropagate() {
        assertThrows(InterruptedException.class, () -> Ferron.complete(chunk("API"), batch -> {
            throw new InterruptedException();
        }));
    }

    @Test void workerErrorsAndPrematureEofAreNotReports() {
        for (String input : new String[]{"", "{\"error\":\"source unavailable\"}\n"}) {
            Ferron.Responses reader = Ferron.jsonLines(
                    new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)));
            assertThrows(IOException.class, reader::next);
        }
    }
}
