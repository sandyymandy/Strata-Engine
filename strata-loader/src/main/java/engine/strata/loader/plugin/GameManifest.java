package engine.strata.loader.plugin;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import engine.strata.loader.StrataBootException;
import engine.strata.loader.util.StrataLogger;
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
 * Parsed representation of a game's {@code game_manifest.json}.
 *
 * <p>The manifest is the root configuration file that defines which Plugins and
 * Add-ons make up a specific game experience. It lives inside the game's own
 * subdirectory under the instance {@code /games} folder.
 *
 * <p>Example:
 * <pre>{@code
 * {
 *   "game_id":          "my_awesome_game",
 *   "game_name":        "My Awesome Game",
 *   "engine_version":   "0.1.0-alpha",
 *   "required_plugins": [ "strata-base", "my_plugin" ],
 *   "addons":           []
 * }
 * }</pre>
 */
public record GameManifest(
        String       gameId,
        String       gameName,
        String       engineVersion,
        List<String> requiredPlugins,
        List<String> addons,
        Path         manifestPath
) {
    private static final Logger LOG  = StrataLogger.get(GameManifest.class);
    private static final Gson   GSON = new Gson();

    // ===============================================================
    // Loading
    // ===============================================================

    /**
     * Loads and parses a manifest from the given {@link Path}.
     *
     * @param path the path to the {@code game_manifest.json} file.
     * @return a fully populated {@link GameManifest}.
     * @throws StrataBootException if the file is missing or malformed.
     */
    public static GameManifest load(Path path) {
        if (!Files.exists(path)) {
            throw new StrataBootException(
                "[GameManifest] - Fatal - game_manifest.json not found at: "
                + path.toAbsolutePath());
        }

        LOG.debug("[GameManifest] - Reading - {}", path.toAbsolutePath());

        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            JsonObject obj = GSON.fromJson(reader, JsonObject.class);

            String gameId        = requireField(obj, "game_id",   path);
            String gameName      = requireField(obj, "game_name", path);
            String engineVersion = obj.has("engine_version")
                    ? obj.get("engine_version").getAsString() : "unknown";

            List<String> required = parseStringArray(obj, "required_plugins");
            List<String> addons   = parseStringArray(obj, "addons");

            GameManifest manifest = new GameManifest(
                gameId, gameName, engineVersion, required, addons, path);

            LOG.info("[GameManifest] - Loaded - Game '{}' (id: {}, engine: {})",
                gameName, gameId, engineVersion);
            return manifest;

        } catch (IOException e) {
            throw new StrataBootException(
                "[GameManifest] - Fatal - Failed to read manifest at: " + path, e);
        }
    }

    // ===============================================================
    // Helpers
    // ===============================================================

    private static String requireField(JsonObject obj, String key, Path source) {
        if (!obj.has(key) || obj.get(key).getAsString().isBlank()) {
            throw new StrataBootException(
                "[GameManifest] - Fatal - Missing required field '" + key
                + "' in manifest: " + source);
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
