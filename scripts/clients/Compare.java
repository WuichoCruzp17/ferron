import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import ferron.Ferron;
import java.nio.file.Files;
import java.nio.file.Paths;
import static java.nio.charset.StandardCharsets.UTF_8;

public class Compare {
    public static void main(String[] args) throws Exception {
        JsonObject options = JsonParser.parseString(
            new String(Files.readAllBytes(Paths.get(args[0])), UTF_8)).getAsJsonObject();
        JsonObject report = Ferron.executeBatch(Paths.get(args[1]), Paths.get(args[2]), options,
            chunk -> chunk.items().size());
        System.out.println(report);
    }
}
