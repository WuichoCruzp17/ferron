import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import ferron.Ferron;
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
