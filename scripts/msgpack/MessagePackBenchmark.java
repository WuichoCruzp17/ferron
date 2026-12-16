import com.google.gson.JsonObject;
import ferron.Ferron;
import ferron.MessagePackClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

public class MessagePackBenchmark {
    public static void main(String[] args) throws Exception {
        Path binary = Paths.get(args[0]);
        MessagePackClient client = new MessagePackClient();
        Ferron.Dispatcher count = chunk -> chunk.items().size();
        JsonlBenchmark.Runner msgpack = (csv, config) -> client.execute(binary, csv, config, count);
        if (args.length == 1) {
            JsonlBenchmark.run(msgpack, () -> "," + client.bytes(), ",receivedBytes");
            return;
        }

        // Rotate the order so that each encoding runs first, second and last once.
        Path json = Paths.get(args[1]);
        String[] names = {"objects", "positional", "msgpack"};
        JsonlBenchmark.Runner[] runners = {
            (csv, config) -> Ferron.executeBatch(json, csv, config, count),
            (csv, config) -> Ferron.executeBatch(json, csv, config, Ferron.Format.POSITIONAL_V1, count),
            msgpack
        };
        JsonObject config = JsonlBenchmark.config();
        Path file = Files.createTempFile("ferron-compare-", ".csv");
        try {
            JsonlBenchmark.generate(file, 1_000_000, 8);
            System.out.println("round,format," + JsonlBenchmark.COLUMNS);
            for (int round = 0; round < runners.length; round++) {
                for (int offset = 0; offset < runners.length; offset++) {
                    int index = (round + offset) % runners.length;
                    String result = JsonlBenchmark.measure(runners[index], file, config, 1_000_000, 8, 1000);
                    System.out.println((round + 1) + "," + names[index] + "," + result);
                }
            }
        } finally {
            Files.deleteIfExists(file);
        }
    }
}
