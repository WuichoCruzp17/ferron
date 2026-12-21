package ferron;

import com.google.gson.*;
import java.nio.file.*;
import org.pentaho.di.core.exception.*;
import org.pentaho.di.core.row.*;
import org.pentaho.di.trans.*;
import org.pentaho.di.trans.step.*;

public final class FerronInput extends BaseStep implements StepInterface {
    private volatile Process worker;
    private long conversionRejections, numberRejections;
    private long delivered;
    private long receiveNanos, dispatchNanos, putNanos;

    private long pipeNanos, responseBytes;

    private Ferron.Responses timedReader(java.io.InputStream stream, Ferron.Decoder decoder) throws java.io.IOException {
        Ferron.Responses reader = decoder.open(new java.io.FilterInputStream(stream) {
            @Override public int read(byte[] buffer, int offset, int length) throws java.io.IOException {
                long start = System.nanoTime();
                int count = super.read(buffer, offset, length);
                pipeNanos += System.nanoTime() - start;
                if (count > 0) responseBytes += count;
                return count;
            }
        });
        return () -> {
            long start = System.nanoTime();
            JsonObject result = reader.next();
            receiveNanos += System.nanoTime() - start;
            return result;
        };
    }

    FerronInput(StepMeta meta, StepDataInterface data, int copy, TransMeta tm, Trans trans) {
        super(meta, data, copy, tm, trans);
    }

    static Path executable() throws Exception {
        Path jar = Paths.get(FerronInput.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        String filename = java.io.File.separatorChar == '\\' ? "ferron-worker.exe" : "ferron-worker";
        Path binary = jar.resolveSibling(filename);
        if (!Files.isRegularFile(binary) || !Files.isExecutable(binary))
            throw new KettleException("Missing Ferron worker: " + binary);
        return binary;
    }

    static Path csvPath(String source) {
        return source.startsWith("file:") ? Paths.get(java.net.URI.create(source.replace(" ", "%20"))) : Paths.get(source);
    }

    @Override public void stopRunning(StepMetaInterface meta, StepDataInterface data) throws KettleException {
        super.stopRunning(meta, data);
        Process running = worker;
        if (running != null) running.destroyForcibly();
    }

    @Override public boolean processRow(StepMetaInterface meta, StepDataInterface data) throws KettleException {
        FerronInputMeta input = (FerronInputMeta) meta;
        try {
            if (getStepMeta().getCopies() != 1 || getUniqueStepCountAcrossSlaves() > 1)
                throw new KettleException("Ferron CSV Input requires a single step copy");
            String source = environmentSubstitute(input.csv);
            if (source == null || source.trim().isEmpty()) throw new KettleException("CSV path is required");
            JsonObject config = input.options();
            RowMetaInterface layout = FerronInputMeta.layout(config, getStepname());
            JsonArray columns = config.getAsJsonObject("schema").getAsJsonArray("columns");
            String[] types = new String[columns.size()];
            ColumnParser[] parsers = new ColumnParser[columns.size()];
            for (int i = 0; i < types.length; i++) {
                JsonObject column = columns.get(i).getAsJsonObject();
                parsers[i] = ColumnParser.from(column);
                types[i] = ColumnParser.prepare(column, parsers[i]);
            }
            Path path = csvPath(source);
            boolean profile = input.profileEnabled(this);
            boolean prefetch = input.prefetchEnabled();
            long start = System.nanoTime();
            DirectRows.Sink sink = new DirectRows.Sink() {
                public boolean stopped() { return isStopped(); }
                public void put(Object[] row) throws Exception {
                    long beforePut = profile ? System.nanoTime() : 0;
                    putRow(layout, row);
                    if (profile) putNanos += System.nanoTime() - beforePut;
                    incrementLinesInput();
                    delivered++;
                }
                public void rejected(long line, int i) {
                    if (parsers[i] instanceof NumberColumn) numberRejections++;
                    if (++conversionRejections <= 100) logBasic("Rejected CSV line " + line +
                            (parsers[i] instanceof NumberColumn ? " INVALID_NUMBER" : " INVALID_DATE") + " field=" + layout.getValueMeta(i).getName() + " format=" + parsers[i].pattern);
                }
            };
            DirectRows direct = input.binary ? new DirectRows(types, parsers, sink) : null;
            Ferron.Decoder decoder = input.binary ? new TypedClient(types.length, direct) : PdiJson::open;
            Ferron.Decoder reader = profile ? stream -> timedReader(stream, decoder) : decoder;
            Ferron.Dispatcher dispatch = chunk -> {
                long entered = profile ? System.nanoTime() : 0;
                try {
                    if (direct != null) return direct.dispatch(chunk);
                    Long sequence = chunk.sequence();
                    long accepted = 0;
                    records: for (JsonElement element : chunk.items()) {
                        if (isStopped()) throw new InterruptedException("Transformation stopped");
                        // positional-v1 represents both absent fields and explicit nulls as PDI null.
                        JsonArray item = element.getAsJsonArray();
                        if (item.size() != 7 || item.get(5).getAsJsonArray().size() != types.length)
                            throw new KettleException("Invalid positional row width");
                        JsonArray payload = item.get(5).getAsJsonArray();
                        Object[] row = new Object[layout.size()];
                        int i = 0;
                        for (; i < types.length; i++) {
                            JsonElement value = payload.get(i);
                            if (parsers[i] == null) {
                                row[i] = convert(value, types[i]);
                                continue;
                            }
                            try {
                                row[i] = parsers[i].parseText(value.isJsonNull() ? null : value.getAsString());
                            } catch (java.time.DateTimeException | NumberFormatException invalid) {
                                sink.rejected(item.get(1).getAsLong(), i);
                                continue records;
                            }
                        }
                        row[i++] = chunk.chunkId();
                        row[i++] = sequence;
                        row[i++] = chunk.action();
                        row[i++] = item.get(1).getAsLong();
                        row[i] = convert(item.get(4), "string");
                        sink.put(row);
                        accepted++;
                    }
                    return accepted;
                } finally {
                    if (profile) dispatchNanos += System.nanoTime() - entered;
                }
            };
            java.util.function.Consumer<Process> started = process -> {
                worker = process;
                if (isStopped()) process.destroyForcibly();
            };
            logBasic("Ferron transport=" + (input.binary ? "FTB1" : "JSON") + " prefetch=" + prefetch);
            JsonObject report = input.binary
                    ? Ferron.run(executable(), path, config, prefetch ? "--typed-v1-prefetch" : "--typed-v1",
                            dispatch, reader, started, true, profile)
                    : Ferron.executeTrackedRows(executable(), path, config, dispatch, started, reader, prefetch, profile);
            if (profile) {
                long total = System.nanoTime() - start;
                logBasic("Ferron profile rows=" + delivered + " prefetch=" + prefetch
                        + " totalMs=" + total / 1000000
                        + " receiveAndDecodeMs=" + receiveNanos / 1000000
                        + " pipeReadMs=" + pipeNanos / 1000000
                        + " decodeMs=" + (receiveNanos - pipeNanos) / 1000000
                        + " responseBytes=" + responseBytes
                        + " prepareRowsMs=" + (dispatchNanos - putNanos) / 1000000
                        + " putRowMs=" + putNanos / 1000000
                        + " otherMs=" + (total - receiveNanos - dispatchNanos) / 1000000);
                if (report.has("rustProfile")) logBasic("Ferron Rust profile " + report.get("rustProfile"));
            }
            if (!isStopped()) checkReport(report, input.strict);
            setOutputDone();
            return false;
        } catch (Exception e) {
            if (isStopped()) return false;
            throw new KettleException("Ferron CSV Input: " + e.getMessage(), e);
        } finally {
            worker = null;
        }
    }

    private static Object convert(JsonElement value, String type) {
        if (value == null || value.isJsonNull()) return null;
        switch (type) {
            case "integer": return value.getAsLong();
            case "float": return value.getAsDouble();
            case "boolean": return value.getAsBoolean();
            case "json": case "vector": return value.toString();
            default: return value.getAsString();
        }
    }

    private void checkReport(JsonObject report, boolean strict) throws KettleException {
        JsonObject metrics = report.getAsJsonObject("metrics");
        long workerRejections = metrics.get("rejectedCount").getAsLong();
        long rejected = workerRejections + conversionRejections;
        setLinesInput(metrics.get("totalRead").getAsLong());
        setLinesRejected(rejected);
        String status = report.get("status").getAsString();
        if (conversionRejections == 0) {
            logBasic("Ferron " + status + " " + metrics);
        } else {
            if ("COMPLETED".equals(status)) status = "PARTIAL_SUCCESS";
            // The worker counts all dispatched items. Only putRow confirms PDI delivery.
            logBasic("Ferron " + status + " totalRead=" + getLinesInput() + " delivered=" + delivered +
                    " rejectedCount=" + rejected + " workerRejected=" + workerRejections +
                    " invalidDates=" + (conversionRejections - numberRejections) + " invalidNumbers=" + numberRejections +
                    " chunksProcessed=" + metrics.get("chunksProcessed"));
        }
        for (JsonElement entry : report.getAsJsonArray("items")) {
            JsonObject item = entry.getAsJsonObject();
            if ("REJECTED".equals(item.get("status").getAsString()))
                logBasic("Rejected CSV line " + item.get("sourceLine") + " " + item.get("errors"));
        }
        if (report.getAsJsonArray("errors").size() > 0 ||
                !("COMPLETED".equals(status) || ("PARTIAL_SUCCESS".equals(status) && rejected > 0 && !strict))) {
            throw new KettleException("Ferron " + status + ", rejected=" + rejected + ", errors=" + report.get("errors"));
        }
    }
}
