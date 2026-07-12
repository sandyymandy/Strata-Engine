package engine.strata.core.world.block.model;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import engine.strata.api.registry.Identifier;
import engine.strata.api.resource.ResourceManager;
import engine.strata.api.resource.ResourceProvider;
import engine.strata.core.util.CoreLogger;
import engine.strata.core.world.block.FaceMaterial;
import org.apache.logging.log4j.Logger;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

// ===============================================================
// StrmatLoader
// ===============================================================

/**
 * Loads and caches {@code .strmat} material definition files.
 *
 * <p>A {@code .strmat} file is a JSON asset at
 * {@code assets/{namespace}/materials/{path}.strmat} that declares a set of
 * named PBR materials. Each material maps a variable name (e.g. {@code "top"},
 * {@code "side"}, {@code "all"}) to a full {@link FaceMaterial} specification:
 *
 * <pre>
 * {
 *   "materials": {
 *     "top": {
 *       "albedo":    "strata:textures/blocks/grass_top",
 *       "roughness": 0.90,
 *       "metallic":  0.0
 *     },
 *     "side": {
 *       "albedo":    "strata:textures/blocks/grass_side",
 *       "roughness": 0.90
 *     },
 *     "bottom": {
 *       "albedo":    "strata:textures/blocks/dirt",
 *       "roughness": 0.95
 *     }
 *   }
 * }
 * </pre>
 *
 * <p>The identifier {@code strata:materials/blocks/grass} resolves to
 * {@code assets/strata/materials/blocks/grass.strmat} on the classpath.
 * A missing field in a material entry falls back to the
 * {@link FaceMaterial.Builder} defaults (roughness {@code 0.85}, AO {@code 1.0},
 * all other channels {@code 0.0}).
 */
public final class StrmatLoader {

    private static final Logger LOG = CoreLogger.get(StrmatLoader.class);

    /** Cache: strmat identifier → resolved variable → FaceMaterial. */
    private final Map<Identifier, Map<String, FaceMaterial>> cache = new HashMap<>();

    // ===============================================================
    // Public API
    // ===============================================================

    /**
     * Returns the material map for the given strmat identifier, loading it from
     * disk on first call. Returns an empty map when the file cannot be found or
     * parsed so the model loader can apply its own fallback.
     *
     * @param id the strmat identifier (e.g. {@code strata:materials/blocks/grass}).
     * @return an unmodifiable map from variable name to {@link FaceMaterial}.
     */
    public Map<String, FaceMaterial> load(Identifier id) {
        return cache.computeIfAbsent(id, this::loadFromDisk);
    }

    /** Clears the cached entries. */
    public void clearCache() {
        cache.clear();
    }

    // ===============================================================
    // Disk loading
    // ===============================================================

    private Map<String, FaceMaterial> loadFromDisk(Identifier id) {
        Identifier fileId = Identifier.of(id.namespace, id.path + ".strmat");
        try (InputStream is = openResource(fileId)) {
            if (is == null) {
                LOG.warn("[StrmatLoader] - Missing - {} not found", fileId);
                return Collections.emptyMap();
            }
            JsonObject root = JsonParser.parseReader(new InputStreamReader(is)).getAsJsonObject();
            if (!root.has("materials")) {
                LOG.warn("[StrmatLoader] - Invalid - {} has no \"materials\" object", fileId);
                return Collections.emptyMap();
            }
            Map<String, FaceMaterial> result = new HashMap<>();
            JsonObject mats = root.getAsJsonObject("materials");
            for (Map.Entry<String, JsonElement> entry : mats.entrySet()) {
                if (entry.getValue().isJsonObject()) {
                    result.put(entry.getKey(), parseMaterial(entry.getValue().getAsJsonObject()));
                } else {
                    LOG.warn("[StrmatLoader] - Skipped - Variable '{}' in {} is not an object",
                            entry.getKey(), fileId);
                }
            }
            LOG.debug("[StrmatLoader] - Loaded - {} ({} variable(s))", fileId, result.size());
            return Collections.unmodifiableMap(result);
        } catch (Exception e) {
            LOG.error("[StrmatLoader] - Error - Failed to load {}", fileId, e);
            return Collections.emptyMap();
        }
    }

    // ===============================================================
    // Material parsing
    // ===============================================================

    /**
     * Parses a single PBR material entry. Supported keys:
     * <ul>
     *   <li>{@code albedo}    — texture identifier string (required).</li>
     *   <li>{@code roughness} — float constant or texture identifier.</li>
     *   <li>{@code metallic}  — float constant or texture identifier.</li>
     *   <li>{@code normals}   — texture identifier.</li>
     *   <li>{@code ao}        — float constant or texture identifier.</li>
     *   <li>{@code emission}  — float constant or texture identifier.</li>
     * </ul>
     * Omitted channels fall back to the {@link FaceMaterial.Builder} defaults.
     */
    private FaceMaterial parseMaterial(JsonObject obj) {
        Identifier albedo = obj.has("albedo")
                ? Identifier.of(obj.get("albedo").getAsString())
                : Identifier.ofEngine("textures/blocks/missing");

        FaceMaterial.Builder builder = new FaceMaterial.Builder(albedo);

        if (obj.has("roughness")) builder.roughness(parseChannel(obj.get("roughness")));
        if (obj.has("metallic"))  builder.metallic(parseChannel(obj.get("metallic")));
        if (obj.has("normals"))   builder.normal(parseChannel(obj.get("normals")));
        if (obj.has("ao"))        builder.ambientOcclusion(parseChannel(obj.get("ao")));
        if (obj.has("emission"))  builder.emissive(parseChannel(obj.get("emission")));

        return builder.build();
    }

    /**
     * Parses a channel entry: a JSON number becomes a constant, a string becomes
     * a texture identifier.
     */
    private FaceMaterial.Channel parseChannel(JsonElement element) {
        String raw = element.getAsString();
        try {
            return FaceMaterial.Channel.constant(Float.parseFloat(raw));
        } catch (NumberFormatException ignored) {
            return FaceMaterial.Channel.texture(Identifier.of(raw));
        }
    }

    // ===============================================================
    // Resource loading
    // ===============================================================

    /**
     * Opens a {@code .strmat} file under the {@code assets} root. Tries the
     * resource manager (addon packs) first, then falls back to the context class
     * loader for built-in core assets.
     */
    private static InputStream openResource(Identifier fileId) {
        ResourceManager resources = ResourceProvider.resourceManager();
        if (resources != null) {
            try {
                Optional<InputStream> s = resources.getResource("assets", fileId);
                if (s.isPresent()) return s.get();
            } catch (Exception ignored) {}
        }
        String cpPath = fileId.getResourcePath("assets");
        InputStream s = Thread.currentThread()
                .getContextClassLoader().getResourceAsStream(cpPath);
        if (s != null) return s;
        return StrmatLoader.class.getClassLoader().getResourceAsStream(cpPath);
    }
}
