package ferron;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

final class BatchConfiguration {
    private BatchConfiguration() {}

    static JsonObject prepare(JsonObject options) {
        JsonObject config = options.deepCopy();
        config.addProperty("version", 1);
        if (!config.has("concurrency")) config.addProperty("concurrency", 1);
        if (!"1".equals(config.get("concurrency").toString())) {
            throw new IllegalArgumentException("Java requires concurrency = 1");
        }
        if (!config.has("errorPolicy")) config.addProperty("errorPolicy", "FAIL_FAST");
        if (!config.has("rules")) config.add("rules", new JsonArray());
        return config;
    }
}
