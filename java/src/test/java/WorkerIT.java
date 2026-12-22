import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import ferron.Ferron;
import ferron.BatchOptions;
import ferron.BatchSchema;
import ferron.BatchColumn;
import ferron.BatchResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

// Default package keeps the two standalone launchers callable without reflection.
@Timeout(value = 60, unit = TimeUnit.SECONDS)
class WorkerIT {
    private static Path worker;

    @BeforeAll static void locateWorker() {
        String file = java.io.File.separatorChar == '\\' ? "ferron-worker.exe" : "ferron-worker";
        worker = Paths.get(System.getProperty("ferron.worker", "target/release/" + file)).toAbsolutePath();
        assertTrue(Files.isRegularFile(worker) && Files.isExecutable(worker),
                "Build ferron-worker or set -Dferron.worker to a trusted executable. Expected " + worker);
    }

    @ParameterizedTest
    @EnumSource(Ferron.Format.class)
    void typedContractAndFailures(Ferron.Format format) throws Exception {
        BatchSchema schema = BatchSchema.builder("Customer")
                .column(BatchColumn.builder("id", BatchColumn.Type.INTEGER).primaryKey(true).build())
                .column(BatchColumn.builder("name", BatchColumn.Type.STRING).updatable(true).build())
                .column(BatchColumn.builder("note", BatchColumn.Type.STRING).nullable(true).updatable(true).build())
                .build();
        BatchOptions job = BatchOptions.builder(schema).defaultAction(BatchOptions.Action.INSERT)
                .chunkSize(2).reportMode(BatchOptions.ReportMode.METRICS).build();
        Path root = Paths.get("tests/contract");
        JsonObject fixture = JsonParser.parseString(new String(
                Files.readAllBytes(root.resolve("config.json")), UTF_8)).getAsJsonObject();
        assertEquals(fixture, job.toJson());

        Path csv = root.resolve("input.csv");
        BatchResult result = Ferron.execute(worker, csv, job, format, chunk -> chunk.items().size());
        assertEquals(BatchResult.Status.PARTIAL_SUCCESS, result.status());
        assertEquals(3, result.metrics().totalRead());
        assertEquals(2, result.metrics().insertedCount());
        assertEquals(1, result.metrics().rejectedCount());
        BatchResult.Item rejected = result.items().get(0);
        assertEquals(BatchResult.ItemStatus.REJECTED, rejected.status());
        assertEquals(BatchResult.Stage.BUSINESS_RULE, rejected.errors().get(0).stage());
        assertEquals("MISSING_REQUIRED_FIELD", rejected.errors().get(0).code());
        assertThrows(UnsupportedOperationException.class, () -> result.items().clear());
        JsonObject exported = result.toJson();
        BatchResult restored = BatchResult.fromJson(exported);
        exported.getAsJsonObject("metrics").addProperty("totalRead", -1);
        assertThrows(IllegalArgumentException.class, () -> BatchResult.fromJson(exported));
        assertEquals(result.toJson(), restored.toJson());

        fixture.addProperty("reportMode", "full");
        BatchResult failed = Ferron.execute(worker, csv, BatchOptions.fromJson(fixture), format,
                chunk -> { throw new java.io.IOException("synthetic"); });
        assertEquals(BatchResult.Stage.DB_EXECUTION, failed.errors().get(0).stage());
        assertEquals("JAVA_DISPATCH_ERROR", failed.errors().get(0).code());
        assertEquals(2, failed.metrics().unknownCount());
        assertEquals(BatchResult.ChunkStatus.UNKNOWN, failed.chunks().get(0).status());
        assertNull(failed.chunks().get(0).affectedRows());
    }

    @Test void typedDefaultUsesObjectContract() throws Exception {
        Path root = Paths.get("tests/contract");
        JsonObject config = JsonParser.parseString(new String(
                Files.readAllBytes(root.resolve("config.json")), UTF_8)).getAsJsonObject();
        Ferron.Dispatcher callback = chunk -> chunk.items().size();
        Path csv = root.resolve("input.csv");
        JsonObject legacy = Ferron.executeBatch(worker, csv, config, callback);
        JsonObject typed = Ferron.execute(worker, csv, BatchOptions.fromJson(config), callback).toJson();
        legacy.remove("durationMs");
        typed.remove("durationMs");
        assertEquals(legacy, typed);
    }

    @Test void sharedContract() throws Exception {
        ContractTest.main(new String[]{worker.toString()});
    }

    @Test void standaloneSmoke() throws Exception {
        assertTrue(Smoke.class.desiredAssertionStatus(), "Smoke requires -ea");
        Smoke.main(new String[]{worker.toString()});
    }

    @ParameterizedTest
    @EnumSource(Ferron.Format.class)
    void emptyAndHeaderOnlyFilesCompleteWithoutDispatch(Ferron.Format format, @TempDir Path dir)
            throws Exception {
        JsonObject options = JsonParser.parseString(new String(
                Files.readAllBytes(Paths.get("tests/contract/config.json")), UTF_8)).getAsJsonObject();
        Path csv = dir.resolve("empty customers.csv");
        for (String content : new String[]{"", "id,name,note\n"}) {
            Files.write(csv, content.getBytes(UTF_8));
            JsonObject report = Ferron.executeBatch(worker, csv, options, format,
                    batch -> { throw new AssertionError("Unexpected dispatch"); });
            assertEquals("COMPLETED", report.get("status").getAsString());
            JsonObject metrics = report.getAsJsonObject("metrics");
            assertEquals(0, metrics.get("totalRead").getAsLong());
            assertEquals(0, metrics.get("chunksProcessed").getAsLong());
        }
    }
}
