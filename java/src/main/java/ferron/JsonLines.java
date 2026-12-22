package ferron;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import static java.nio.charset.StandardCharsets.UTF_8;

final class JsonLines {
    private JsonLines() {}

    static Ferron.Responses open(InputStream stream) {
        BufferedReader reader = new BufferedReader(new InputStreamReader(stream, UTF_8));
        return () -> readMessage(reader);
    }

    private static JsonObject readMessage(BufferedReader input) throws IOException {
        String line = input.readLine();
        if (line == null) throw new IOException("Ferron stopped before sending a report");
        JsonObject response = JsonParser.parseString(line).getAsJsonObject();
        if (response.has("error")) throw new IOException(response.get("error").getAsString());
        return response;
    }
}
