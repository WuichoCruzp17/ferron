package ferron;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

class WorkerCommandTest {
    @Test void keepsPathsAsSeparateArgumentsAndPreservesCsvBase() {
        Path worker = Paths.get("local tools", "ferron-worker");
        Path csv = Paths.get("incoming", "customers & partners.csv");
        assertEquals(Arrays.asList(worker.toAbsolutePath().toString(), csv.toString()),
                WorkerCommand.arguments(worker, csv, null, false));
        assertEquals(Arrays.asList(worker.toAbsolutePath().toString(), csv.toString(),
                "--typed-v1-prefetch", "--profile"),
                WorkerCommand.arguments(worker, csv, "--typed-v1-prefetch", true));
    }
}
