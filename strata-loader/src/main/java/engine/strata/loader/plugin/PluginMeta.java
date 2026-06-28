package engine.strata.loader.plugin;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import engine.strata.loader.StrataBootException;

import java.io.Reader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Parsed representation of a plugin's {@code strata.plugin.json} descriptor.
 *
 * <p>Example descriptor:
 * <pre>{@code
 * {
 *   "id":             "my_plugin",
 *   "name":           "My Plugin",
 *   "version":        "1.0.0",
 *   "description":    "Does cool things.",
 *   "depends":        { "strata-base": ">=0.1.0" },
 *   "mixins":         [ "my_plugin.mixins.json" ],
 *   "embedded_addon": "assets/",
 *   "entrypoints": {
 *     "pre_launch":     [ "com.example.MyPreLaunch" ],
 *     "initialization": [ "com.example.MyInit" ]
 *   }
 * }
 * }</pre>
 *
 * <p>{@code embedded_addon} is an optional path inside the JAR to the built-in
 * Add-on root. A plugin may declare at most one embedded Add-on.
 */
public record PluginMeta(
        String                    id,
        String                    name,
        String                    version,
        String                    description,
        List<String>              dependencies,
        List<String>              mixinConfigs,
        String                    embeddedAddonPath,
        Map<String, List<String>> entrypoints
) {
    private static final Gson GSON = new Gson();

    // ===============================================================
    // Parsing
    // ===============================================================

    /**
     * Parses a {@code strata.plugin.json} from an open {@link Reader}.
     *
     * @param reader     an open reader positioned at the start of the JSON document.
     * @param sourceName a human-readable name for the source (used in error messages).
     * @return a fully populated {@link PluginMeta}.
     * @throws StrataBootException if the JSON is malformed or missing required fields.
     */
    public static PluginMeta parse(Reader reader, String sourceName) {
        JsonObject obj;
        try {
            obj = GSON.fromJson(reader, JsonObject.class);
        } catch (Exception e) {
            throw new StrataBootException(
                "[PluginMeta] - Fatal - Failed to parse descriptor '" + sourceName + "'.", e);
        }

        String id      = requireField(obj, "id",      sourceName);
        String name    = obj.has("name")        ? obj.get("name").getAsString()        : id;
        String version = obj.has("version")     ? obj.get("version").getAsString()     : "0.0.0";
        String desc    = obj.has("description") ? obj.get("description").getAsString() : "";
        String addon   = obj.has("embedded_addon") ? obj.get("embedded_addon").getAsString() : null;

        List<String> deps = new ArrayList<>();
        if (obj.has("depends")) {
            obj.getAsJsonObject("depends").keySet().forEach(deps::add);
        }

        List<String> mixins = new ArrayList<>();
        if (obj.has("mixins")) {
            obj.getAsJsonArray("mixins").forEach(e -> mixins.add(e.getAsString()));
        }

        Map<String, List<String>> entrypoints = new java.util.LinkedHashMap<>();
        if (obj.has("entrypoints")) {
            JsonObject ep = obj.getAsJsonObject("entrypoints");
            for (String stage : ep.keySet()) {
                List<String> classes = new ArrayList<>();
                ep.getAsJsonArray(stage).forEach(e -> classes.add(e.getAsString()));
                entrypoints.put(stage, Collections.unmodifiableList(classes));
            }
        }

        return new PluginMeta(id, name, version, desc,
            Collections.unmodifiableList(deps),
            Collections.unmodifiableList(mixins),
            addon,
            Collections.unmodifiableMap(entrypoints));
    }

    // ===============================================================
    // Helpers
    // ===============================================================

    private static String requireField(JsonObject obj, String key, String src) {
        if (!obj.has(key) || obj.get(key).getAsString().isBlank()) {
            throw new StrataBootException(
                "[PluginMeta] - Fatal - Descriptor '" + src
                + "' is missing required field '" + key + "'.");
        }
        return obj.get(key).getAsString().trim();
    }
}
