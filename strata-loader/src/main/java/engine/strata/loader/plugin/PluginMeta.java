package engine.strata.loader.plugin;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import engine.strata.api.registry.Identifier;
import engine.strata.loader.StrataBootException;

import java.io.Reader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Parsed representation of a plugin's {@code strata.plugin.json} descriptor.
 *
 * <p>The plugin {@code id} field is parsed into a fully validated
 * {@link Identifier} at load time, enforcing the {@code namespace:path}
 * contract on all plugin ids from the moment they enter the system.
 *
 * <p>The {@code "depends"} block is parsed into formal
 * {@link DependencyConstraint} objects rather than raw strings, pairing each
 * dependency's {@link Identifier} with a parsed {@link VersionRange} so
 * {@link PluginGraph} can perform real version validation during DAG
 * resolution rather than only checking that an id exists.
 *
 * <p>{@code embedded_addon} is parsed into an {@link Identifier} for
 * consistency with the engine's resource-naming conventions, rather than
 * being kept as a raw in-JAR path string. The identifier's
 * {@link Identifier#toAssetBase()} form (or a directly-supplied path-style
 * value) is what {@link engine.strata.loader.resource.JarAddonPack}
 * resolves to find the actual files inside the JAR.
 *
 * <p>Example descriptor:
 * <pre>{@code
 * {
 *   "id":             "my_plugin:core",
 *   "name":           "My Plugin",
 *   "version":        "1.0.0",
 *   "description":    "Does cool things.",
 *   "depends":        { "strata:base": ">=0.1.0" },
 *   "mixins":         [ "my_plugin.mixins.json" ],
 *   "embedded_addon": "my_plugin:assets",
 *   "entrypoints": {
 *     "pre_launch":     [ "com.example.MyPreLaunch" ],
 *     "initialization": [ "com.example.MyInit" ]
 *   }
 * }
 * }</pre>
 *
 * <p>A plugin may declare at most one embedded Add-on.
 */
public record PluginMeta(
        Identifier                    pluginId,
        String                        name,
        String                        version,
        String                        description,
        List<DependencyConstraint>    dependencies,
        List<String>                  mixinConfigs,
        Identifier                    embeddedAddonId,
        Map<String, List<String>>     entrypoints
) {
    private static final Gson GSON = new Gson();

    // ===============================================================
    // Convenience Accessor
    // ===============================================================

    /**
     * Returns the plugin's {@link Identifier} as a plain string, equivalent
     * to {@code pluginId().toString()}. Provided for logging convenience.
     *
     * @return the plugin id string in {@code "namespace:path"} form.
     */
    public String id() {
        return pluginId.toString();
    }

    // ===============================================================
    // Parsing
    // ===============================================================

    /**
     * Parses a {@code strata.plugin.json} from an open {@link Reader}.
     *
     * <p>The {@code "id"} field is validated and parsed into an {@link Identifier}
     * immediately, failing fast if it contains illegal characters. Every entry
     * in {@code "depends"} is parsed into a {@link DependencyConstraint}.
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

        String rawId = requireField(obj, "id", sourceName);
        Identifier pluginId;
        try {
            pluginId = Identifier.of(rawId);
        } catch (Exception e) {
            throw new StrataBootException(
                "[PluginMeta] - Fatal - Plugin id '" + rawId + "' in '" + sourceName
                + "' is not a valid Identifier. Must be 'namespace:path' using [a-z0-9_.-/:] characters.", e);
        }

        String name    = obj.has("name")        ? obj.get("name").getAsString()        : rawId;
        String version = obj.has("version")     ? obj.get("version").getAsString()     : "0.0.0";
        String desc    = obj.has("description") ? obj.get("description").getAsString() : "";

        Identifier embeddedAddonId = null;
        if (obj.has("embedded_addon")) {
            String rawAddon = obj.get("embedded_addon").getAsString();
            try {
                embeddedAddonId = Identifier.of(rawAddon);
            } catch (Exception e) {
                throw new StrataBootException(
                    "[PluginMeta] - Fatal - embedded_addon '" + rawAddon + "' in '" + sourceName
                    + "' is not a valid Identifier. Must be 'namespace:path'.", e);
            }
        }

        List<DependencyConstraint> deps = new ArrayList<>();
        if (obj.has("depends")) {
            JsonObject dependsObj = obj.getAsJsonObject("depends");
            for (String depId : dependsObj.keySet()) {
                String rawRange = dependsObj.get(depId).getAsString();
                deps.add(DependencyConstraint.parse(depId, rawRange, sourceName));
            }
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

        return new PluginMeta(pluginId, name, version, desc,
            Collections.unmodifiableList(deps),
            Collections.unmodifiableList(mixins),
            embeddedAddonId,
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
