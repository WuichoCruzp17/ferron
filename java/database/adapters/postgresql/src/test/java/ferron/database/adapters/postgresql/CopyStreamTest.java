package ferron.database.adapters.postgresql;

import org.junit.jupiter.api.*;
import java.io.ByteArrayOutputStream;
import java.sql.*;
import java.util.*;
import java.util.concurrent.CancellationException;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class CopyStreamTest {
    private Connection db;
    private final Recording channel = new Recording();
    private final List<Object[]> rows = Arrays.asList(new Object[]{"a"}, new Object[]{null}, new Object[]{""});

    private class Recording implements CopyStream.Channel {
        ByteArrayOutputStream payload = new ByteArrayOutputStream();
        int starts, ends, cancels, sends;
        int failAt;
        public void start() { starts++; payload.reset(); }
        public void send(byte[] bytes, int length) { sends++; payload.write(bytes, 0, length); }
        public void cancel() { cancels++; }
        public long end() throws Exception {
            ends++;
            try (Statement s = db.createStatement()) { s.executeUpdate("insert into t values(1)"); }
            if (ends == failAt) return -1;
            return new String(payload.toByteArray(), UTF_8).chars().filter(c -> c == '\n').count();
        }
    }

    @BeforeEach void init() throws Exception {
        db = DriverManager.getConnection("jdbc:h2:mem:");
        try (Statement s = db.createStatement()) { s.execute("create table t(id int)"); }
    }
    @AfterEach void cleanup() throws Exception { db.close(); }

    private CopyStream stream(int interval) throws Exception {
        return new CopyStream(db, channel, new int[]{Types.VARCHAR}, interval);
    }

    @Test void singleTransactionAcrossBatches() throws Exception {
        try (CopyStream writer = stream(0)) {
            assertEquals(0, writer.accept(rows, () -> false));
            assertEquals(0, writer.accept(rows, () -> false));
            assertEquals(6, writer.finish(() -> false));
            assertEquals(1, channel.starts);
            assertEquals(1, channel.sends);
            assertEquals("\"a\"\n\n\"\"\n\"a\"\n\n\"\"\n", new String(channel.payload.toByteArray(), UTF_8));
        }
        assertTrue(db.getAutoCommit());
    }

    @Test void exactIntervalIndependentOfBatch() throws Exception {
        try (CopyStream writer = stream(4)) {
            assertEquals(0, writer.accept(rows, () -> false));
            assertEquals(4, writer.accept(rows, () -> false));
            assertEquals(2, writer.finish(() -> false));
            assertEquals(2, channel.ends);
        }
    }

    @Test void priorCommitsSurviveFailedInterval() throws Exception {
        channel.failAt = 2;
        try (CopyStream writer = stream(1)) {
            assertThrows(IllegalStateException.class, () -> writer.accept(rows, () -> false));
            assertThrows(IllegalStateException.class, () -> writer.finish(() -> false));
            assertTrue(writer.profile().contains("committed=1 "));
        }
        try (Statement s = db.createStatement(); ResultSet r = s.executeQuery("select count(*) from t")) {
            assertTrue(r.next());
            assertEquals(1, r.getInt(1));
        }
        assertTrue(db.getAutoCommit());
    }

    @Test void unicodeAcrossBufferBoundary() throws Exception {
        char[] chars = new char[262142];
        Arrays.fill(chars, 'x');
        String value = new String(chars) + "\ud83d\udca1";
        try (CopyStream writer = stream(0)) {
            writer.accept(Collections.singletonList(new Object[]{value}), () -> false);
            assertEquals(1, writer.finish(() -> false));
            assertTrue(channel.sends > 1);
            assertEquals("\"" + value + "\"\n", new String(channel.payload.toByteArray(), UTF_8));
        }
    }

    @Test void cancellationNeverCommits() throws Exception {
        try (CopyStream writer = stream(0)) {
            writer.accept(rows, () -> false);
            assertThrows(CancellationException.class, () -> writer.finish(() -> true));
        }
        assertEquals(1, channel.cancels);
        assertEquals(0, channel.ends);
        assertTrue(db.getAutoCommit());
    }

    @Test void refusesSharedTransaction() throws Exception {
        db.setAutoCommit(false);
        assertThrows(IllegalArgumentException.class, () -> stream(0));
        assertFalse(db.getAutoCommit());
    }
    @Test void buffersBoundariesAndValidation() throws Exception {
        for (int size : new int[]{-1, 0, 128, 257, 1536, 8192})
            assertThrows(IllegalArgumentException.class, () ->
                    new CopyStream(db, channel, new int[]{Types.VARCHAR}, 0, size));
        for (int size : new int[]{256, 512, 1024, 2048, 4096}) {
            char[] prefix = new char[size * 1024 - 2];
            Arrays.fill(prefix, 'a');
            String value = new String(prefix) + "\ud83d\udca1";
            Recording sink = new Recording();
            try (CopyStream copy = new CopyStream(db, sink, new int[]{Types.VARCHAR}, 0, size)) {
                copy.accept(Collections.singletonList(new Object[]{value}), () -> false);
                assertEquals(1, copy.finish(() -> false));
                assertEquals(2, sink.sends);
                assertTrue(copy.profile().contains("bufferKiB=" + size + " "));
                assertEquals("\"" + value + "\"\n", new String(sink.payload.toByteArray(), UTF_8));
            }
        }
    }
}
