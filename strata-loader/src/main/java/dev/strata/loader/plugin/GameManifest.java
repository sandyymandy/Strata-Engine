package dev.strata.loader.plugin;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.strata.loader.StrataBootException;
import dev.strata.loader.util.StrataLogger;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Parsed representation of {@code game_manifest.json}.
 *
 * <p>The manifest is the root configuration file that defines which Plugins
 * and (eventually) Add-ons make up a specific game experience.
 *
 * <p>Example:
 * <pre>{@code
 * {
 *   "game_name":       "My Awesome Game",
 *   "engine_version":  "0.1.0-alpha",
 *   "required_plugins": [ "strata-base", "my_plugin" ],
 *   "addons": []
 * }
 * }</pre>
 */
public record GameManifest(
        String gameName,
        String engineVersion,
        List<String> requiredPlugins,
        List<String> addons
) {
    private static final Logger LOG = StrataLogger.get(GameManifest.class);
    private static final Gson GSON = new Gson();

    /**
     * Loads and parses a manifest from the given {@link Path}.
     *
     * @throws StrataBootException if the file is missing or malformed.
     */
    public static GameManifest load(Path path) {
        if (!Files.exists(path)) {
            throw new StrataBootException(
                    "game_manifest.json not found at: " + path.toAbsolutePath()
                            + ". Pass --manifest <path> to specify a custom location.");
        }

        LOG.debug("[Manifest] Reading: {}", path.toAbsolutePath());
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            JsonObject obj = GSON.fromJson(reader, JsonObject.class);

            String gameName = field(obj, "game_name", path);
            String engineVersion = obj.has("engine_version")
                    ? obj.get("engine_version").getAsString() : "unknown";

            List<String> required = parseStringArray(obj, "required_plugins");
            List<String> addons = parseStringArray(obj, "addons");

            GameManifest manifest = new GameManifest(gameName, engineVersion, required, addons);
            LOG.info("[Manifest] Loaded game '{}' (engine: {})", gameName, engineVersion);
            return manifest;

        } catch (IOException e) {
            throw new StrataBootException(
                    "Failed to read game_manifest.json: " + path, e);
        }
    }

    // -------------------------------------------------------------------------

    private static String field(JsonObject obj, String key, Path source) {
        if (!obj.has(key) || obj.get(key).getAsString().isBlank()) {
            throw new StrataBootException(
                    "game_manifest.json ('" + source + "') is missing required field '" + key + "'.");
        }
        return obj.get(key).getAsString().trim();
    }

    private static List<String> parseStringArray(JsonObject obj, String key) {
        List<String> result = new ArrayList<>();
        if (obj.has(key) && obj.get(key).isJsonArray()) {
            JsonArray arr = obj.getAsJsonArray(key);
            arr.forEach(e -> result.add(e.getAsString()));
        }
        return Collections.unmodifiableList(result);
    }
}
