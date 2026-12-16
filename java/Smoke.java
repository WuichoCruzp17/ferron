import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import ferron.Ferron;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

public class Smoke {
    public static void main(String[] args) throws Exception {
        Path worker = Paths.get(args[0]);
        Path csv = Files.createTempFile("customers ", ".csv");
        JsonObject config = JsonParser.parseString(
                "{\"schema\":{\"entityName\":\"Customer\",\"primaryKeys\":[\"id\"],\"columns\":[" +
                "{\"propertyName\":\"id\",\"dataType\":\"integer\",\"nullable\":false," +
                "\"isPrimaryKey\":true,\"isGenerated\":false,\"updatable\":false}]}," +
                "\"defaultAction\":\"INSERT\",\"chunkSize\":1,\"reportMode\":\"metrics\"}").getAsJsonObject();
        try {
            Files.write(csv, "id\n1\n2\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            java.util.List<Integer> ids = new java.util.ArrayList<Integer>();
            JsonObject report = Ferron.executeBatch(worker, csv, config, chunk -> {
                assert chunk.action().equals("INSERT");
                for (JsonElement item : chunk.items()) {
                    ids.add(item.getAsJsonObject().getAsJsonObject("payload").get("id").getAsInt());
                }
                return chunk.items().size();
            });
            assert ids.equals(java.util.Arrays.asList(1, 2)) : report;
            assert report.getAsJsonObject("metrics").get("insertedCount").getAsInt() == 2 : report;
            JsonObject failed = Ferron.executeBatch(worker, csv, config, chunk -> {
                throw new IOException("database unavailable");
            });
            assert failed.getAsJsonArray("errors").size() == 1 : failed;
        } finally {
            Files.deleteIfExists(csv);
        }
        try {
            Ferron.executeBatch(worker, csv, config, chunk -> 0);
            throw new AssertionError("Missing CSV accepted");
        } catch (IOException expected) {
            System.out.println(expected.getMessage());
        }
    }
}
