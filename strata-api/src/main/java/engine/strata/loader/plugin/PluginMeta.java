package engine.strata.loader.plugin;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import engine.strata.api.data.DataContainer;
import engine.strata.api.data.DataFormatException;
import engine.strata.api.data.DataJson;
import engine.strata.api.registry.Identifier;
import engine.strata.api.version.Compatibility;
import engine.strata.api.version.FormatVersion;
import engine.strata.api.version.Version;
import engine.strata.loader.StrataBootException;

import java.io.Reader;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Parsed representation of a plugin's {@code strata.plugin.json} descriptor.
 *
 * <p>The plugin {@code id} field is parsed into a fully validated
 * {@link Identifier} at load time, enforcing the {@code namespace:path}
 * contract on all plugin ids from the moment they enter the system.
 *
 * <p>The dependency blocks - {@code depends}, {@code recommends}, {@code suggests},
 * {@code conflicts} and {@code breaks} - are parsed into formal
 * {@link DependencyConstraint} objects rather than raw strings, pairing each
 * dependency's {@link Identifier} with a parsed {@link VersionRange} and the
 * {@link DependencyKind} it was declared under, so {@link PluginGraph} can perform real
 * version validation during DAG resolution rather than only checking that an id exists.
 *
 * <p>{@code embedded_addon} is parsed into an {@link Identifier} for
 * consistency with the engine's resource-naming conventions, rather than
 * being kept as a raw in-JAR path string. The identifier's
 * {@link Identifier#toPath()} form (or a directly-supplied path-style
 * value) is what Core's embedded-addon pack ({@code JarAddonPack})
 * resolves to find the actual files inside the JAR.
 *
 * <p>Example descriptor:
 * <pre>{@code
 * {
 *   "schema_version": 1,
 *   "id":             "my_plugin:core",
 *   "name":           "My Plugin",
 *   "version":        "1.0.0",
 *   "description":    "Does cool things.",
 *   "authors":        [ "Somebody" ],
 *   "license":        "MIT",
 *   "contact":        { "homepage": "https://example.com" },
 *   "icon":           "assets/my_plugin/icon.png",
 *   "depends":        { "strata:core": ">=0.1.0" },
 *   "recommends":     { "someaddon:main": "*" },
 *   "breaks":         { "oldaddon:main": "<2.0.0" },
 *   "mixins":         [ "my_plugin.mixins.json" ],
 *   "access_widener": "my_plugin.accesswidener",
 *   "embedded_addon": "my_plugin:assets",
 *   "custom":         { "anything": [ 1, 2, 3 ] },
 *   "entrypoints": {
 *     "pre_launch":     [ "com.example.MyPreLaunch" ],
 *     "initialization": [ "com.example.MyInit" ]
 *   }
 * }
 * }</pre>
 *
 * <p>A plugin may declare at most one embedded Add-on.
 *
 * <p>Everything past {@code entrypoints} is metadata nothing in the engine acts on: it is
 * what a plugin says about itself for another plugin, or a list UI, to read back through
 * {@link engine.strata.api.plugin.PluginInfo}. {@code custom} is an arbitrary JSON object
 * an addon reads back as a {@link DataContainer}, which is how it ships its own
 * configuration without a second file.
 */
public record PluginMeta(
        Identifier                    pluginId,
        String                        name,
        String                        version,
        String                        description,
        List<DependencyConstraint>    dependencies,
        List<String>                  mixinConfigs,
        Identifier                    embeddedAddonId,
        Map<String, List<String>>     entrypoints,
        String                        accessWidener,
        List<String>                  authors,
        String                        license,
        Map<String, String>           contact,
        String                        icon,
        DataContainer                 custom
) {
    private static final Gson GSON = new Gson();

    /**
     * The descriptor's own format, declared here because the type that parses a file is
     * the one that owns its version.
     *
     * <p>A descriptor written before the field existed carries none, and is read as
     * version 1 &mdash; the same allowance the authored asset formats make. The remedy
     * for a descriptor this build cannot read is neither of the ones
     * {@link FormatVersion} offers on its own, so the message is composed here.
     *
     * <ul>
     *   <li><b>1</b> &mdash; id, name, version, description, depends, mixins,
     *       embedded_addon, entrypoints, authors, license, contact, icon, custom.</li>
     * </ul>
     */
    public static final FormatVersion FORMAT = FormatVersion.register(
            Identifier.ofEngine("plugin_descriptor"), "strata.plugin.json",
            1, 1, FormatVersion.Scope.ASSET);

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
                "Failed to parse descriptor '" + sourceName + "'.", e);
        }

        String rawId = requireField(obj, "id", sourceName);
        Identifier pluginId;
        try {
            pluginId = Identifier.of(rawId);
        } catch (Exception e) {
            throw new StrataBootException(
                "Plugin id '" + rawId + "' in '" + sourceName
                + "' is not a valid Identifier. Must be 'namespace:path' using [a-z0-9_.-/:] characters.", e);
        }

        requireReadableSchema(obj, sourceName);

        String name    = obj.has("name")        ? obj.get("name").getAsString()        : rawId;
        String version = obj.has("version")     ? obj.get("version").getAsString()     : "0.0.0";
        String desc    = obj.has("description") ? obj.get("description").getAsString() : "";

        /*
         * Parsed and discarded: a version is compared far from here, by dependency
         * resolution, and a descriptor declaring a nonsense one should name itself now
         * rather than surfacing from inside that comparison later.
         */
        try {
            Version.parse(version);
        } catch (RuntimeException notAVersion) {
            throw new StrataBootException(
                "Plugin '" + rawId + "' in '" + sourceName + "' declares version '"
                + version + "', which is not a version.", notAVersion);
        }

        Identifier embeddedAddonId = null;
        if (obj.has("embedded_addon")) {
            String rawAddon = obj.get("embedded_addon").getAsString();
            try {
                embeddedAddonId = Identifier.of(rawAddon);
            } catch (Exception e) {
                throw new StrataBootException(
                    "embedded_addon '" + rawAddon + "' in '" + sourceName
                    + "' is not a valid Identifier. Must be 'namespace:path'.", e);
            }
        }

        List<DependencyConstraint> deps = new ArrayList<>();
        for (DependencyKind kind : DependencyKind.values()) {
            if (!obj.has(kind.key())) {
                continue;
            }
            JsonObject block = obj.getAsJsonObject(kind.key());
            for (String depId : block.keySet()) {
                deps.add(DependencyConstraint.parse(
                        depId, block.get(depId).getAsString(), sourceName, kind));
            }
        }

        List<String> mixins = new ArrayList<>();
        if (obj.has("mixins")) {
            obj.getAsJsonArray("mixins").forEach(e -> mixins.add(e.getAsString()));
        }

        Map<String, List<String>> entrypoints = new LinkedHashMap<>();
        if (obj.has("entrypoints")) {
            JsonObject ep = obj.getAsJsonObject("entrypoints");
            for (String stage : ep.keySet()) {
                List<String> classes = new ArrayList<>();
                ep.getAsJsonArray(stage).forEach(e -> classes.add(e.getAsString()));
                entrypoints.put(stage, Collections.unmodifiableList(classes));
            }
        }

        List<String> authors = new ArrayList<>();
        if (obj.has("authors")) {
            obj.getAsJsonArray("authors").forEach(e -> authors.add(e.getAsString()));
        }

        Map<String, String> contact = new LinkedHashMap<>();
        if (obj.has("contact")) {
            JsonObject contactObj = obj.getAsJsonObject("contact");
            for (String key : contactObj.keySet()) {
                contact.put(key, contactObj.get(key).getAsString());
            }
        }

        String license = obj.has("license") ? obj.get("license").getAsString() : "";
        String icon    = obj.has("icon")    ? obj.get("icon").getAsString()    : "";

        DataContainer custom = obj.has("custom")
            ? readCustom(obj.getAsJsonObject("custom"), sourceName)
            : DataContainer.create();

        return new PluginMeta(pluginId, name, version, desc,
            Collections.unmodifiableList(deps),
            Collections.unmodifiableList(mixins),
            embeddedAddonId,
            Collections.unmodifiableMap(entrypoints),
            obj.has("access_widener") ? obj.get("access_widener").getAsString() : "",
            Collections.unmodifiableList(authors),
            license,
            Collections.unmodifiableMap(contact),
            icon,
            custom);
    }

    // ===============================================================
    // Schema
    // ===============================================================

    private static void requireReadableSchema(JsonObject obj, String source) {
        if (!obj.has("schema_version")) {
            return;
        }
        int declared = obj.get("schema_version").getAsInt();
        Compatibility verdict = FORMAT.check(declared);
        if (verdict.isReadable()) {
            return;
        }
        throw new StrataBootException(
            "Descriptor '" + source + "' declares schema_version " + declared
            + ", which this build does not read; it reads " + FORMAT.current() + ". "
            + (verdict == Compatibility.TOO_NEW
                ? "Update the engine, or install a build of the addon that matches this one."
                : "The addon predates every descriptor this build understands and must be updated."));
    }

    // ===============================================================
    // Custom values
    // ===============================================================

    /*
     * Re-serialised and handed to DataJson rather than converted here. This class had its
     * own JSON-to-container converter, written before there was a shared one; keeping it
     * would mean two answers in the engine to "what does this JSON mean", which is the
     * thing the data-driven foundation exists to prevent. The cost is one small block
     * written out and read back once at boot.
     */
    private static DataContainer readCustom(JsonObject custom, String source) {
        try {
            return DataJson.parse(new StringReader(custom.toString()), source);
        } catch (DataFormatException notReadable) {
            throw new StrataBootException(
                "The 'custom' block of '" + source + "' is not readable. "
                + notReadable.getMessage(), notReadable);
        }
    }

    // ===============================================================
    // Helpers
    // ===============================================================

    private static String requireField(JsonObject obj, String key, String src) {
        if (!obj.has(key) || obj.get(key).getAsString().isBlank()) {
            throw new StrataBootException(
                "Descriptor '" + src
                + "' is missing required field '" + key + "'.");
        }
        return obj.get(key).getAsString().trim();
    }
}
