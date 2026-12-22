package ferron;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Function;

/** A worker report. Diagnostic lists can be incomplete in metrics mode. */
public final class BatchResult {
    public enum Status { COMPLETED, PARTIAL_SUCCESS, FAILED, CANCELLED }
    public enum ItemStatus { SUCCEEDED, FAILED, REJECTED, UNDISPATCHED, UNKNOWN }
    public enum ChunkStatus { SUCCEEDED, UNKNOWN, UNDISPATCHED }
    public enum Stage { SOURCE_INGESTION, BUSINESS_RULE, DB_EXECUTION, API_EXECUTION, JOB }

    private final JsonObject data;
    private final Status status;
    private final long durationMs;
    private final Metrics metrics;
    private final List<Failure> errors;
    private final List<Item> items;
    private final List<Chunk> chunks;

    /** Import a detached snapshot of an existing Gson report. */
    public static BatchResult fromJson(JsonObject report) {
        return new BatchResult(report.deepCopy());
    }

    // The worker response belongs exclusively to this result.
    BatchResult(JsonObject report) {
        data = report;
        status = JsonFields.choice(data, "status", Status.class);
        durationMs = JsonFields.count(data, "durationMs");
        metrics = new Metrics(JsonFields.object(data.get("metrics"), "metrics"));
        errors = read(data, "errors", Failure::new);
        items = read(data, "items", Item::new);
        chunks = read(data, "chunks", Chunk::new);
    }

    public Status status() { return status; }
    public long durationMs() { return durationMs; }
    public Metrics metrics() { return metrics; }
    public List<Failure> errors() { return errors; }
    public List<Item> items() { return items; }
    public List<Chunk> chunks() { return chunks; }
    public JsonObject toJson() { return data.deepCopy(); }

    private static <T> List<T> read(JsonObject data, String field, Function<JsonObject, T> decode) {
        List<T> values = new ArrayList<>();
        for (JsonElement value : JsonFields.array(data, field)) {
            values.add(decode.apply(JsonFields.object(value, field)));
        }
        return Collections.unmodifiableList(values);
    }

    public static final class Metrics {
        private final long totalRead;
        private final long validCount;
        private final long insertedCount;
        private final long updatedCount;
        private final long upsertedCount;
        private final long apiDispatchedCount;
        private final long rejectedCount;
        private final long failedCount;
        private final long unknownCount;
        private final long undispatchedCount;
        private final long undeliveredSourceCount;
        private final long chunksProcessed;
        private final long chunksSucceeded;
        private final long chunksFailed;

        private Metrics(JsonObject data) {
            totalRead = JsonFields.count(data, "totalRead");
            validCount = JsonFields.count(data, "validCount");
            insertedCount = JsonFields.count(data, "insertedCount");
            updatedCount = JsonFields.count(data, "updatedCount");
            upsertedCount = JsonFields.count(data, "upsertedCount");
            apiDispatchedCount = JsonFields.count(data, "apiDispatchedCount");
            rejectedCount = JsonFields.count(data, "rejectedCount");
            failedCount = JsonFields.count(data, "failedCount");
            unknownCount = JsonFields.count(data, "unknownCount");
            undispatchedCount = JsonFields.count(data, "undispatchedCount");
            undeliveredSourceCount = JsonFields.count(data, "undeliveredSourceCount");
            chunksProcessed = JsonFields.count(data, "chunksProcessed");
            chunksSucceeded = JsonFields.count(data, "chunksSucceeded");
            chunksFailed = JsonFields.count(data, "chunksFailed");
        }

        public long totalRead() { return totalRead; }
        public long validCount() { return validCount; }
        public long insertedCount() { return insertedCount; }
        public long updatedCount() { return updatedCount; }
        public long upsertedCount() { return upsertedCount; }
        public long apiDispatchedCount() { return apiDispatchedCount; }
        public long rejectedCount() { return rejectedCount; }
        public long failedCount() { return failedCount; }
        public long unknownCount() { return unknownCount; }
        public long undispatchedCount() { return undispatchedCount; }
        public long undeliveredSourceCount() { return undeliveredSourceCount; }
        public long chunksProcessed() { return chunksProcessed; }
        public long chunksSucceeded() { return chunksSucceeded; }
        public long chunksFailed() { return chunksFailed; }
    }

    /** Failure messages can contain sensitive application or source data. */
    public static final class Failure {
        private final Stage stage;
        private final String code, message, scope, chunkId;

        private Failure(JsonObject data) {
            stage = JsonFields.choice(data, "stage", Stage.class);
            code = JsonFields.name(data, "code");
            message = JsonFields.string(data.get("message"), "message");
            scope = JsonFields.optionalText(data, "scope");
            chunkId = JsonFields.optionalText(data, "chunkId");
        }
        public Stage stage() { return stage; }
        public String code() { return code; }
        public String message() { return message; }
        public String scope() { return scope; }
        public String chunkId() { return chunkId; }
    }

    public static final class Item {
        private final long recordIndex, sourceLine;
        private final ItemStatus status;
        private final BatchOptions.Action action;
        private final List<Failure> errors;

        private Item(JsonObject data) {
            recordIndex = JsonFields.count(data, "recordIndex");
            sourceLine = JsonFields.count(data, "sourceLine");
            status = JsonFields.choice(data, "status", ItemStatus.class);
            action = JsonFields.optionalText(data, "action") == null ? null
                    : JsonFields.choice(data, "action", BatchOptions.Action.class);
            errors = read(data, "errors", Failure::new);
        }
        public long recordIndex() { return recordIndex; }
        public long sourceLine() { return sourceLine; }
        public ItemStatus status() { return status; }
        public BatchOptions.Action action() { return action; }
        public List<Failure> errors() { return errors; }
    }

    public static final class Chunk {
        private final String chunkId;
        private final BatchOptions.Action action;
        private final ChunkStatus status;
        private final long itemCount;
        private final Long affectedRows, resultCount;

        private Chunk(JsonObject data) {
            chunkId = JsonFields.name(data, "chunkId");
            action = JsonFields.choice(data, "action", BatchOptions.Action.class);
            status = JsonFields.choice(data, "status", ChunkStatus.class);
            itemCount = JsonFields.count(data, "itemCount");
            affectedRows = optionalCount(data, "affectedRows");
            resultCount = optionalCount(data, "resultCount");
        }
        private static Long optionalCount(JsonObject data, String key) {
            return !data.has(key) || data.get(key).isJsonNull() ? null : JsonFields.count(data, key);
        }
        public String chunkId() { return chunkId; }
        public BatchOptions.Action action() { return action; }
        public ChunkStatus status() { return status; }
        public long itemCount() { return itemCount; }
        public Long affectedRows() { return affectedRows; }
        public Long resultCount() { return resultCount; }
    }
}
