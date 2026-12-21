package ferron;

import com.google.gson.*;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.time.DateTimeException;

// One instance per step. Decode the entire frame before dispatching any row.
final class DirectRows {
    interface Sink {
        void put(Object[] row) throws Exception;
        void rejected(long line, int column);
        boolean stopped();
    }

    private final String[] types;
    private final ColumnParser[] parsers;
    private final Sink sink;
    private Object[][] pending;

    DirectRows(String[] types, ColumnParser[] parsers, Sink sink) {
        this.types = types;
        this.parsers = parsers;
        this.sink = sink;
    }

    void decode(ByteBuffer b, int count) throws IOException {
        int width = types.length;
        Object[][] rows = new Object[count][];
        for (int i = 0; i < count; i++) {
            Object[] row = new Object[width + 5];
            row[width + 3] = b.getLong();
            int size = b.getInt();
            row[width + 4] = size == -1 ? null : TypedClient.string(b, size);
            for (int j = 0; j < width; j++) row[j] = cell(b, types[j]);
            rows[i] = row;
        }
        if (b.hasRemaining()) throw new IOException("Trailing frame data");
        pending = rows;
    }

    private static Object cell(ByteBuffer b, String type) throws IOException {
        int tag = b.get();
        if (tag == 0) return null;
        boolean json = "json".equals(type) || "vector".equals(type);
        switch (tag) {
            case 1: case 2:
                if ("boolean".equals(type)) return tag == 2;
                if (json) return Boolean.toString(tag == 2);
                break;
            case 3:
                long integer = b.getLong();
                if ("integer".equals(type)) return integer;
                if ("float".equals(type)) return (double) integer;
                if (json) return Long.toString(integer);
                break;
            case 4:
                double number = b.getDouble();
                if ("float".equals(type)) return number;
                if (json) return Double.toString(number);
                break;
            case 5:
                String text = TypedClient.string(b, b.getInt());
                if (json) return new JsonPrimitive(text).toString();
                if ("integer".equals(type) || "float".equals(type) || "boolean".equals(type)) break;
                return text;
            case 6:
                JsonElement value = JsonParser.parseString(TypedClient.string(b, b.getInt()));
                if (json) return value.toString();
                if ("integer".equals(type)) return value.getAsLong();
                break;
            default: throw new IOException("Unknown cell type");
        }
        throw new IOException("Unexpected tag " + tag + " for " + type);
    }

    long dispatch(Ferron.Chunk chunk) throws Exception {
        Object[][] rows = pending;
        pending = null;
        if (rows == null) throw new IOException("Missing direct rows");
        int width = types.length;
        Long sequence = chunk.sequence();
        long accepted = 0;
        records: for (int index = 0; index < rows.length; index++) {
            Object[] row = rows[index];
            // PDI may retain the row. Release only our reference as the batch drains.
            rows[index] = null;
            if (sink.stopped()) throw new InterruptedException("Transformation stopped");
            for (int i = 0; i < width; i++) {
                if (parsers[i] == null) continue;
                try {
                    row[i] = parsers[i].parseText((String) row[i]);
                } catch (DateTimeException | NumberFormatException invalid) {
                    sink.rejected((Long) row[width + 3], i);
                    continue records;
                }
            }
            row[width] = chunk.chunkId();
            row[width + 1] = sequence;
            row[width + 2] = chunk.action();
            sink.put(row);
            accepted++;
        }
        return accepted;
    }
}
