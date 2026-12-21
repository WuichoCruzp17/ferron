package ferron.database.adapters.postgresql;

import ferron.database.core.StreamingWrite;
import java.lang.reflect.Method;
import java.nio.*;
import java.nio.charset.*;
import java.sql.Connection;
import java.util.List;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;

/** One COPY per transaction, independent of the number of input batches. */
final class CopyStream implements StreamingWrite.Stream {
    interface Channel {
        void start() throws Exception;
        void send(byte[] bytes, int length) throws Exception;
        long end() throws Exception;
        void cancel() throws Exception;
    }

    static Channel channel(Object manager, Class<?> api, String sql,
                           ferron.database.jdbc.BeforeFirstWrite.Action initialize) throws Exception {
        Method start = api.getMethod("copyIn", String.class);
        Class<?> type = start.getReturnType();
        Method write = type.getMethod("writeToCopy", byte[].class, int.class, int.class);
        Method end = type.getMethod("endCopy");
        Method cancel = type.getMethod("cancelCopy");
        Method active = type.getMethod("isActive");
        return new Channel() {
            private Object handle;
            public void start() throws Exception {
                initialize.run();
                handle = start.invoke(manager, sql);
            }
            public void send(byte[] b, int n) throws Exception { write.invoke(handle, b, 0, n); }
            public long end() throws Exception { return (Long)end.invoke(handle); }
            public void cancel() throws Exception {
                if (handle != null && (Boolean)active.invoke(handle)) cancel.invoke(handle);
            }
        };
    }

    private final Connection db;
    private final Channel channel;
    private final int[] types;
    private final int limit;
    private final StringBuilder csv = new StringBuilder(65536);
    private ByteBuffer bytes, spare;
    private final BinaryCopy binary;
    private final ExecutorService sender;
    private CompletableFuture<Void> flight;
    private long waitNs;
    private final CharsetEncoder encoder = StandardCharsets.UTF_8.newEncoder();
    private long pending, confirmed, commands, writes, transferred;
    private long encodeNs, sendNs, startNs, endNs, commitNs;
    private boolean transaction, closed;
    private String rollback = "not_required";
    private boolean commitUncertain;

    CopyStream(Connection db, Channel channel, int[] types, int limit) throws Exception {
        this(db, channel, types, limit, 256);
    }

    CopyStream(Connection db, Channel channel, int[] types, int limit, int bufferKiB) throws Exception {
        this(db, channel, types, limit, bufferKiB, false, false);
    }

    CopyStream(Connection db, Channel channel, int[] types, int limit, int bufferKiB,
               boolean useBinary, boolean doubleBuffer) throws Exception {
        if (bufferKiB < 256 || bufferKiB > 4096 || Integer.bitCount(bufferKiB) != 1)
            throw new IllegalArgumentException("Expected 256, 512, 1024, 2048 or 4096 KiB");
        bytes = ByteBuffer.allocate(bufferKiB * 1024);
        if (limit < 0 || !db.getAutoCommit()) throw new IllegalArgumentException("Dedicated connection required");
        binary = useBinary ? new BinaryCopy(types) : null;
        spare = doubleBuffer ? ByteBuffer.allocate(bytes.capacity()) : null;
        sender = doubleBuffer ? Executors.newSingleThreadExecutor(r -> {
            Thread worker = new Thread(r, "Ferron COPY sender");
            worker.setDaemon(true);
            return worker;
        }) : null;
        this.db = db;
        this.channel = channel;
        this.types = types;
        this.limit = limit;
    }

    private static void check(BooleanSupplier stopped) {
        if (stopped.getAsBoolean()) throw new CancellationException();
    }

    // At most one JDBC call in flight. Always join it before endCopy, cancel or rollback.
    private void drain() {
        if (flight == null) return;
        long t = System.nanoTime();
        try { flight.join(); }
        finally {
            flight = null;
            waitNs += System.nanoTime() - t;
        }
    }

    private void transfer(ByteBuffer block) throws Exception {
        long t = System.nanoTime();
        channel.send(block.array(), block.position());
        sendNs += System.nanoTime() - t;
        writes++;
        transferred += block.position();
    }

    private void send(BooleanSupplier stopped) throws Exception {
        check(stopped);
        if (bytes.position() == 0) return;
        if (sender == null) {
            transfer(bytes);
        } else {
            drain();
            check(stopped);
            ByteBuffer block = bytes;
            bytes = spare;
            spare = block;
            flight = CompletableFuture.runAsync(() -> {
                try { transfer(block); }
                catch (Exception error) { throw new CompletionException(error); }
            }, sender);
        }
        bytes.clear();
    }

    private long blocked() { return sender == null ? sendNs : waitNs; }

    private void packBinary(BooleanSupplier stopped) throws Exception {
        int pos = 0;
        while (pos < binary.size()) {
            int n = Math.min(bytes.remaining(), binary.size() - pos);
            bytes.put(binary.data(), pos, n);
            pos += n;
            if (!bytes.hasRemaining()) send(stopped);
        }
        binary.reset();
    }

    private void encode(BooleanSupplier stopped) throws Exception {
        long t = System.nanoTime();
        long before = blocked();
        CharBuffer chars = CharBuffer.wrap(csv);
        encoder.reset();
        while (true) {
            CoderResult status = encoder.encode(chars, bytes, true);
            if (status.isUnderflow()) break;
            if (status.isError()) status.throwException();
            send(stopped);
        }
        csv.setLength(0);
        encodeNs += System.nanoTime() - t - (blocked() - before);
    }

    private void commit(BooleanSupplier stopped) throws Exception {
        if (binary != null) {
            binary.trailer();
            packBinary(stopped);
        }
        send(stopped);
        drain();
        check(stopped);
        long t = System.nanoTime();
        long actual = channel.end();
        endNs += System.nanoTime() - t;
        if (actual != pending) throw new IllegalStateException("COPY count mismatch");
        check(stopped);
        t = System.nanoTime();
        commitUncertain = true;
        db.commit();
        commitUncertain = false;
        transaction = false;
        confirmed += pending;
        pending = 0;
        db.setAutoCommit(true);
        commitNs += System.nanoTime() - t;
    }

    @Override public long accept(List<Object[]> rows, BooleanSupplier stopped) throws Exception {
        if (closed) throw new IllegalStateException("Stream closed");
        long previous = confirmed;
        try {
            int pos = 0;
            while (pos < rows.size()) {
                check(stopped);
                if (!transaction) {
                    long t = System.nanoTime();
                    db.setAutoCommit(false);
                    transaction = true;
                    channel.start();
                    if (binary != null) binary.header();
                    commands++;
                    startNs += System.nanoTime() - t;
                }
                int count = rows.size() - pos;
                if (limit > 0) count = Math.min(count, limit - (int)pending);
                int until = pos + count;
                while (pos < until) {
                    long t = System.nanoTime();
                    if (binary != null) {
                        long before = blocked();
                        while (pos < until && binary.size() < 65536) {
                            check(stopped);
                            binary.row(rows.get(pos++));
                            pending++;
                        }
                        packBinary(stopped);
                        encodeNs += System.nanoTime() - t - (blocked() - before);
                        continue;
                    }
                    while (pos < until && csv.length() < 65536) {
                        check(stopped);
                        CopyCsv.append(csv, rows.get(pos++), types);
                        pending++;
                    }
                    encodeNs += System.nanoTime() - t;
                    encode(stopped);
                }
                if (limit > 0 && pending == limit) commit(stopped);
            }
            return confirmed - previous;
        } catch (Exception failure) {
            abort(failure);
            throw failure;
        }
    }

    @Override public long finish(BooleanSupplier stopped) throws Exception {
        if (closed) throw new IllegalStateException("Stream closed");
        long previous = confirmed;
        try {
            if (transaction) commit(stopped);
            if (sender != null) sender.shutdown();
            closed = true;
            return confirmed - previous;
        } catch (Exception failure) {
            abort(failure);
            throw failure;
        }
    }

    private void abort(Exception failure) {
        try { close(); } catch (Exception cleanup) { failure.addSuppressed(cleanup); }
    }

    @Override public void close() throws Exception {
        if (closed) return;
        closed = true;
        if (sender != null) sender.shutdown();
        if (transaction) {
            try {
                try { drain(); }
                finally { channel.cancel(); }
            }
            finally {
                rollback = "failed";
                db.rollback();
                rollback = "completed";
                db.setAutoCommit(true);
            }
        }
    }

    @Override public String profile() {
        return "COPY committed=" + confirmed + " commands=" + commands + " bufferKiB=" + bytes.capacity()/1024 + " writes=" + writes +
                " bytes=" + transferred + " encodeMs=" + encodeNs/1000000 + " sendMs=" + sendNs/1000000 +
                " startMs=" + startNs/1000000 + " endMs=" + endNs/1000000 + " commitMs=" + commitNs/1000000
                + " format=" + (binary == null ? "CSV" : "BINARY") + " doubleBuffer=" + (sender != null)
                + " waitMs=" + waitNs/1000000 + " rollback=" + rollback + (commitUncertain ? " commitOutcome=unknown" : "");
    }
}
