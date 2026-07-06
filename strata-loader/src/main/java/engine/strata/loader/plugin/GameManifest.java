package engine.strata.loader.plugin;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import engine.strata.api.registry.Identifier;
import engine.strata.loader.StrataBootException;
import engine.strata.loader.util.StrataLogger;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Parsed representation of a game's {@code game_manifest.json}.
 *
 * <p>Every instance holds exactly one game, distributed as a single
 * {@code game.zip} at the instance root, containing at its root:
 * <ul>
 *   <li>{@code game_manifest.json} — this descriptor.</li>
 *   <li>{@code icon.png} — launcher tile icon (optional).</li>
 *   <li>{@code banner.png} — launcher tile banner (optional).</li>
 *   <li>{@code plugins/} — plugin JARs bundled with the game.</li>
 *   <li>{@code addons/} — addon zips or folders bundled with the game.</li>
 * </ul>
 *
 * <p>The zip is never extracted. The launcher reads the manifest and assets
 * virtually via {@link engine.strata.loader.resource.GameZipView}. When
 * launching, {@link engine.strata.loader.instance.GameZipInstaller} copies
 * only missing plugins and addons from the zip into the instance.
 *
 * <p>The {@code game_id} field is parsed into a validated {@link Identifier}
 * at load time, so the game id participates in the same namespacing system
 * used by registries, assets, and file paths.
 *
 * <p>Example:
 * <pre>{@code
 * {
 *   "game_id":          "my_studio:awesome_game",
 *   "game_name":        "My Awesome Game",
 *   "engine_version":   "0.1.0-alpha",
 *   "required_plugins": [ "strata:core", "my_plugin:core" ],
 *   "required_addons":  [ "base_assets.zip" ]
 * }
 * }</pre>
 */
public record GameManifest(
        Identifier   gameId,
        String       gameName,
        String       engineVersion,
        List<String> requiredPlugins,
        List<String> requiredAddons,
        Path         sourceZipPath
) {
    private static final Logger LOG  = StrataLogger.get(GameManifest.class);
    private static final Gson   GSON = new Gson();

    // ===============================================================
    // Developer Manifest
    // ===============================================================

    /**
     * Builds a synthetic manifest for developer mode, where the engine boots
     * against the working directory with no packaged {@code game.zip}.
     *
     * <p>It declares no required plugins or addons: in developer mode only the
     * built-in base plugin runs, and any additional content is supplied by the
     * developer's own classpath or instance directories rather than a manifest.
     *
     * @return a manifest describing an empty developer game.
     */
    public static GameManifest developer() {
        return new GameManifest(
                Identifier.of("strata", "dev"),
                "Developer Environment",
                "dev",
                List.of(),
                List.of(),
                null);
    }

    // ===============================================================
    // Parsing
    // ===============================================================

    /**
     * Parses a manifest from an open {@link InputStream} (used when reading
     * directly from a {@link engine.strata.loader.resource.GameZipView}).
     *
     * @param stream     an open stream positioned at the start of the JSON.
     * @param sourceName a human-readable source name for error messages.
     * @param sourceZip  the game zip this manifest was read from, or
     *                   {@code null} if parsed from a plain file.
     * @return a fully populated {@link GameManifest}.
     * @throws StrataBootException if the JSON is malformed or missing required fields.
     */
    public static GameManifest parse(InputStream stream, String sourceName, Path sourceZip) {
        try (Reader reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
            JsonObject obj = GSON.fromJson(reader, JsonObject.class);

            String rawId    = requireField(obj, "game_id",   sourceName);
            String gameName = requireField(obj, "game_name", sourceName);

            Identifier gameId;
            try {
                gameId = Identifier.of(rawId);
            } catch (Exception e) {
                throw new StrataBootException(
                    "[GameManifest] - Fatal - game_id '" + rawId + "' in '" + sourceName
                    + "' is not a valid Identifier. Must be 'namespace:path'.", e);
            }

            String engineVersion = obj.has("engine_version")
                ? obj.get("engine_version").getAsString() : "unknown";

            List<String> plugins = parseStringArray(obj, "required_plugins");
            List<String> addons  = parseStringArray(obj, "required_addons");

            GameManifest manifest = new GameManifest(
                gameId, gameName, engineVersion, plugins, addons, sourceZip);

            LOG.info("[GameManifest] - Loaded - Game '{}' (id: {}, engine: {})",
                gameName, gameId, engineVersion);
            return manifest;

        } catch (IOException e) {
            throw new StrataBootException(
                "[GameManifest] - Fatal - Failed to read manifest from: " + sourceName, e);
        }
    }

    // ===============================================================
    // Helpers
    // ===============================================================

    private static String requireField(JsonObject obj, String key, String src) {
        if (!obj.has(key) || obj.get(key).getAsString().isBlank()) {
            throw new StrataBootException(
                "[GameManifest] - Fatal - Missing required field '" + key
                + "' in manifest: " + src);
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
