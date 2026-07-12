package engine.strata.core.world.block.model;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import engine.strata.api.registry.Identifier;
import engine.strata.api.resource.ResourceManager;
import engine.strata.api.resource.ResourceProvider;
import engine.strata.core.util.CoreLogger;
import engine.strata.core.world.block.FaceMaterial;
import org.apache.logging.log4j.Logger;
import org.joml.Vector3f;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

// ===============================================================
// BlockModelLoader
// ===============================================================

/**
 * Loads, caches, and resolves block models from JSON assets.
 *
 * <h3>Material variable format</h3>
 * Each entry in the {@code "textures"} object is now a PBR material
 * definition that maps directly to a {@link FaceMaterial}:
 *
 * <pre>
 * "textures": {
 *   "top": {
 *     "albedo":    "strata:textures/blocks/grass_top",
 *     "roughness": 0.3,
 *     "metallic":  0.0,
 *     "normals":   "strata:textures/blocks/grass_top_n",
 *     "ao":        "strata:textures/blocks/grass_top_ao",
 *     "emission":  "strata:textures/blocks/grass_top_e"
 *   },
 *   "bottom": { "albedo": "strata:textures/blocks/dirt" }
 * }
 * </pre>
 *
 * Omitting a channel sets its factor to {@code 0.0}. A plain string value
 * ({@code "all": "strata:textures/blocks/stone"}) is accepted for backwards
 * compatibility with archetype parents and produces an albedo-only material.
 * Alias references ({@code "particle": "#top"}) work as before.
 *
 * <h3>Load priority</h3>
 * For every identifier the loader first tries the resource manager (addon
 * packs), then falls back to the context class loader (covers core's own
 * built-in assets in both dev and production without manifest changes).
 *
 * <h3>Built-in archetype fallbacks</h3>
 * Code-generated archetypes are used when no JSON file is found:
 * {@code strata:cube}, {@code strata:cube_all}, {@code strata:cube_bottom_top},
 * {@code strata:air}.
 */
public class BlockModelLoader {

    private static final Logger LOGGER = CoreLogger.get(BlockModelLoader.class);

    private final Map<Identifier, BlockModel> modelCache    = new HashMap<>();
    private final Map<Identifier, BlockModel> resolvedCache = new HashMap<>();

    /** Loads and caches {@code .strmat} material definition files. */
    private final StrmatLoader strmatLoader = new StrmatLoader();

    // ===============================================================
    // Public API
    // ===============================================================

    /** Returns the resolved model for the given identifier, loading it on first call. */
    public BlockModel loadModel(Identifier modelId) {
        BlockModel cached = resolvedCache.get(modelId);
        if (cached != null) return cached;

        if (!modelCache.containsKey(modelId)) {
            loadRaw(modelId);
        }

        return resolveModel(modelId);
    }

    public void clearCache() {
        modelCache.clear();
        resolvedCache.clear();
        strmatLoader.clearCache();
        LOGGER.info("[BlockModelLoader] - Cache - Cleared.");
    }

    public int getCachedModelCount() { return resolvedCache.size(); }

    // ===============================================================
    // Raw loading
    // ===============================================================

    private void loadRaw(Identifier modelId) {
        Identifier fileId = Identifier.of(modelId.namespace,
                "models/block/" + modelId.path + ".json");
        try (InputStream is = openResource(fileId)) {
            if (is != null) {
                JsonObject json = JsonParser.parseReader(new InputStreamReader(is))
                        .getAsJsonObject();
                BlockModel model = parseModel(modelId, json);
                modelCache.put(modelId, model);
                LOGGER.debug("[BlockModelLoader] - Loaded - {} (disk)", modelId);
                return;
            }
        } catch (Exception e) {
            LOGGER.error("[BlockModelLoader] - Error - Failed parsing model {}", modelId, e);
        }

        BlockModel builtin = getBuiltInModel(modelId);
        if (builtin != null) {
            LOGGER.debug("[BlockModelLoader] - Loaded - {} (builtin)", modelId);
            modelCache.put(modelId, builtin);
            return;
        }

        LOGGER.warn("[BlockModelLoader] - Missing - Model not found: {} — using fallback", modelId);
        modelCache.put(modelId, makeMissingModel(modelId));
    }

    // ===============================================================
    // Parsing
    // ===============================================================

    private BlockModel parseModel(Identifier id, JsonObject json) {
        BlockModel.Builder builder = BlockModel.builder().id(id);

        if (json.has("parent")) {
            builder.parent(parseModelRef(json.get("parent").getAsString()));
        }

        /*
         * "materials" can be either:
         *  - A string identifier pointing to a .strmat file:
         *      "materials": "strata:materials/blocks/grass"
         *    → stored as a materialsRef; the strmat is loaded during resolution.
         *  - A JSON object with inline material entries (legacy / still supported):
         *      "materials": { "all": { "albedo": "..." } }
         *    → parsed directly into the materials map.
         *
         * "textures" (old plain-string format) is also still accepted for
         * backwards compatibility with archetype parents.
         */
        if (json.has("materials")) {
            JsonElement matsElem = json.get("materials");
            if (matsElem.isJsonObject()) {
                // Inline object format — parse each entry directly
                JsonObject mats = matsElem.getAsJsonObject();
                for (Map.Entry<String, JsonElement> entry : mats.entrySet()) {
                    if (entry.getValue().isJsonObject()) {
                        builder.material(entry.getKey(),
                                parseMaterial(entry.getValue().getAsJsonObject()));
                    } else {
                        builder.materialRaw(entry.getKey(), entry.getValue().getAsString());
                    }
                }
            } else {
                // String reference to a .strmat file
                builder.materialsRef(Identifier.of(matsElem.getAsString()));
            }
        } else if (json.has("textures")) {
            // Legacy plain-string / alias format (archetype models like cube_all)
            JsonObject textures = json.getAsJsonObject("textures");
            for (Map.Entry<String, JsonElement> entry : textures.entrySet()) {
                builder.materialRaw(entry.getKey(), entry.getValue().getAsString());
            }
        }

        if (json.has("elements")) {
            for (JsonElement elem : json.getAsJsonArray("elements")) {
                builder.addElement(parseElement(elem.getAsJsonObject()));
            }
        }

        return builder.build();
    }

    /**
     * Parses a PBR material object from a texture variable:
     * <pre>
     * {
     *   "albedo":    "strata:textures/blocks/grass_top",
     *   "roughness": 0.3,
     *   "metallic":  0.0,
     *   "normals":   "strata:textures/blocks/grass_top_n",
     *   "ao":        "strata:textures/blocks/grass_top_ao",
     *   "emission":  "strata:textures/blocks/grass_top_e"
     * }
     * </pre>
     *
     * <p>Any omitted channel defaults to a constant of {@code 0.0}.
     * The {@code "albedo"} key is required; missing it is a loader error
     * and the missing-texture identifier is substituted.
     */
    private FaceMaterial parseMaterial(JsonObject obj) {
        Identifier albedo = obj.has("albedo")
                ? Identifier.of(obj.get("albedo").getAsString())
                : Identifier.ofEngine("textures/blocks/missing");

        FaceMaterial.Builder builder = new FaceMaterial.Builder(albedo);

        if (obj.has("roughness")) {
            builder.roughness(parseChannel(obj.get("roughness")));
        } else {
            builder.roughness(FaceMaterial.Channel.constant(0.85f)); // sensible terrain default
        }
        if (obj.has("metallic")) {
            builder.metallic(parseChannel(obj.get("metallic")));
        } else {
            builder.metallic(FaceMaterial.Channel.constant(0.0f));
        }
        if (obj.has("normals")) {
            builder.normal(parseChannel(obj.get("normals")));
        } else {
            builder.normal(FaceMaterial.Channel.constant(0.0f));
        }
        if (obj.has("ao")) {
            builder.ambientOcclusion(parseChannel(obj.get("ao")));
        } else {
            builder.ambientOcclusion(FaceMaterial.Channel.constant(1.0f)); // fully unoccluded
        }
        if (obj.has("emission")) {
            builder.emissive(parseChannel(obj.get("emission")));
        } else {
            builder.emissive(FaceMaterial.Channel.constant(0.0f));
        }

        return builder.build();
    }

    /**
     * Parses a single PBR channel. If the JSON element is a number it becomes a
     * constant; if it is a string it is treated as a texture identifier.
     */
    private FaceMaterial.Channel parseChannel(JsonElement element) {
        if (element.isJsonObject() || element.isJsonArray()) {
            return FaceMaterial.Channel.constant(0.0f);
        }
        String raw = element.getAsString();
        try {
            float value = Float.parseFloat(raw);
            return FaceMaterial.Channel.constant(value);
        } catch (NumberFormatException ignored) {
        }
        // It's a string but not a number — treat as texture identifier
        return FaceMaterial.Channel.texture(Identifier.of(raw));
    }

    private BlockModel.Element parseElement(JsonObject json) {
        Vector3f from = parseVec3(json.getAsJsonArray("from"));
        Vector3f to   = parseVec3(json.getAsJsonArray("to"));

        Map<BlockModel.Face, BlockModel.FaceData> faces = new EnumMap<>(BlockModel.Face.class);
        if (json.has("faces")) {
            JsonObject facesJson = json.getAsJsonObject("faces");
            for (Map.Entry<String, JsonElement> entry : facesJson.entrySet()) {
                BlockModel.Face face = BlockModel.Face.fromString(entry.getKey());
                if (face != null) {
                    faces.put(face, parseFaceData(entry.getValue().getAsJsonObject()));
                }
            }
        }
        return new BlockModel.Element(from, to, faces);
    }

    private BlockModel.FaceData parseFaceData(JsonObject json) {
        String matVar = json.has("texture") ? json.get("texture").getAsString() : "#missing";

        BlockModel.Face cullface = null;
        if (json.has("cullface")) {
            cullface = BlockModel.Face.fromString(json.get("cullface").getAsString());
        }

        int rotation = json.has("rotation") ? json.get("rotation").getAsInt() : 0;

        float[] uv = null;
        if (json.has("uv")) {
            JsonArray a = json.getAsJsonArray("uv");
            uv = new float[]{ a.get(0).getAsFloat(), a.get(1).getAsFloat(),
                              a.get(2).getAsFloat(), a.get(3).getAsFloat() };
        }

        return new BlockModel.FaceData(matVar, null, cullface, rotation, uv);
    }

    private Vector3f parseVec3(JsonArray a) {
        return new Vector3f(a.get(0).getAsFloat(), a.get(1).getAsFloat(), a.get(2).getAsFloat());
    }

    private Identifier parseModelRef(String ref) {
        if (ref.contains(":")) {
            String[] parts = ref.split(":", 2);
            return Identifier.of(parts[0], stripModelDirPrefix(parts[1]));
        }
        return Identifier.ofEngine(stripModelDirPrefix(ref));
    }

    private static String stripModelDirPrefix(String path) {
        if (path.startsWith("block/"))  return path.substring(6);
        if (path.startsWith("blocks/")) return path.substring(7);
        if (path.startsWith("item/"))   return path.substring(5);
        return path;
    }

    // ===============================================================
    // Resolution
    // ===============================================================

    private BlockModel resolveModel(Identifier modelId) {
        BlockModel model = modelCache.get(modelId);
        if (model == null) return makeMissingModel(modelId);

        BlockModel merged = getRawMerged(modelId);

        /*
         * If the merged model (or any ancestor) references a .strmat file, load
         * its material map and inject it into the merged model now — before alias
         * resolution — so face variable references like "#top" can resolve to the
         * strmat-supplied FaceMaterials.
         */
        if (merged.getMaterialsRef() != null) {
            Map<String, FaceMaterial> strmatMaterials =
                    strmatLoader.load(merged.getMaterialsRef());
            if (!strmatMaterials.isEmpty()) {
                // Merge: strmat supplies base values, any inline materials override
                Map<String, FaceMaterial> combined =
                        new java.util.HashMap<>(strmatMaterials);
                combined.putAll(merged.getMaterials()); // inline wins
                merged = new BlockModel(
                        merged.getId(), null, merged.getElements(),
                        combined, merged.getMaterialAliases(), null, false);
            }
        }

        BlockModel resolved = merged.resolveMaterials();
        resolvedCache.put(modelId, resolved);
        return resolved;
    }

    private BlockModel getRawMerged(Identifier modelId) {
        if (!modelCache.containsKey(modelId)) loadRaw(modelId);
        BlockModel model = modelCache.get(modelId);
        if (model == null) return makeMissingModel(modelId);
        if (!model.hasParent()) return model;
        BlockModel rawParent = getRawMerged(model.getParentId());
        return model.mergeWithParent(rawParent);
    }

    // ===============================================================
    // Built-in archetype models
    // ===============================================================

    private BlockModel getBuiltInModel(Identifier id) {
        if (!id.namespace.equals("strata")) return null;
        return switch (id.path) {
            case "cube"            -> makeCube(id);
            case "cube_all"        -> makeCubeAll(id);
            case "cube_bottom_top" -> makeCubeBottomTop(id);
            case "air"             -> makeAir(id);
            default                -> null;
        };
    }

    private BlockModel makeCube(Identifier id) {
        Map<BlockModel.Face, BlockModel.FaceData> faces = new EnumMap<>(BlockModel.Face.class);
        faces.put(BlockModel.Face.UP,    faceData("#up",    BlockModel.Face.UP));
        faces.put(BlockModel.Face.DOWN,  faceData("#down",  BlockModel.Face.DOWN));
        faces.put(BlockModel.Face.NORTH, faceData("#north", BlockModel.Face.NORTH));
        faces.put(BlockModel.Face.SOUTH, faceData("#south", BlockModel.Face.SOUTH));
        faces.put(BlockModel.Face.WEST,  faceData("#west",  BlockModel.Face.WEST));
        faces.put(BlockModel.Face.EAST,  faceData("#east",  BlockModel.Face.EAST));
        return BlockModel.builder()
                .id(id)
                .addElement(new BlockModel.Element(
                        new Vector3f(0,0,0), new Vector3f(16,16,16), faces))
                .build();
    }

    private BlockModel makeCubeAll(Identifier id) {
        return BlockModel.builder()
                .id(id)
                .addElement(new BlockModel.Element(
                        new Vector3f(0,0,0), new Vector3f(16,16,16), allFaces("#all")))
                .materialAlias("particle", "#all")
                .build();
    }

    private BlockModel makeCubeBottomTop(Identifier id) {
        Map<BlockModel.Face, BlockModel.FaceData> faces = new EnumMap<>(BlockModel.Face.class);
        faces.put(BlockModel.Face.UP,    faceData("#top",    BlockModel.Face.UP));
        faces.put(BlockModel.Face.DOWN,  faceData("#bottom", BlockModel.Face.DOWN));
        faces.put(BlockModel.Face.NORTH, faceData("#side",   BlockModel.Face.NORTH));
        faces.put(BlockModel.Face.SOUTH, faceData("#side",   BlockModel.Face.SOUTH));
        faces.put(BlockModel.Face.WEST,  faceData("#side",   BlockModel.Face.WEST));
        faces.put(BlockModel.Face.EAST,  faceData("#side",   BlockModel.Face.EAST));
        return BlockModel.builder()
                .id(id)
                .addElement(new BlockModel.Element(
                        new Vector3f(0,0,0), new Vector3f(16,16,16), faces))
                .materialAlias("particle", "#side")
                .build();
    }

    private BlockModel makeAir(Identifier id) {
        return BlockModel.builder().id(id).build();
    }

    private BlockModel makeMissingModel(Identifier id) {
        Identifier missingTex = Identifier.ofEngine("textures/blocks/missing");
        FaceMaterial missingMat = new FaceMaterial.Builder(missingTex).build();
        Map<BlockModel.Face, BlockModel.FaceData> faces = new EnumMap<>(BlockModel.Face.class);
        for (BlockModel.Face f : BlockModel.Face.values()) {
            faces.put(f, new BlockModel.FaceData(null, missingMat, f, 0, null));
        }
        Map<String, FaceMaterial> mats = new HashMap<>();
        mats.put("all", missingMat);
        return new BlockModel(id, null,
                java.util.Collections.singletonList(
                        new BlockModel.Element(
                                new Vector3f(0,0,0), new Vector3f(16,16,16), faces)),
                mats, java.util.Collections.emptyMap(), null, true);
    }

    // ===============================================================
    // Helpers
    // ===============================================================

    private static BlockModel.FaceData faceData(String var, BlockModel.Face cullface) {
        return new BlockModel.FaceData(var, null, cullface, 0, null);
    }

    private static Map<BlockModel.Face, BlockModel.FaceData> allFaces(String var) {
        Map<BlockModel.Face, BlockModel.FaceData> map = new EnumMap<>(BlockModel.Face.class);
        for (BlockModel.Face f : BlockModel.Face.values()) map.put(f, faceData(var, f));
        return map;
    }

    // ===============================================================
    // Resource loading
    // ===============================================================

    /**
     * Opens a resource under the {@code assets} root by identifier, trying the
     * resource manager first (addon packs), then falling back to the context
     * class loader (core's own built-in assets in dev and production).
     */
    private static InputStream openResource(Identifier fileId) {
        ResourceManager resources = ResourceProvider.resourceManager();
        if (resources != null) {
            try {
                Optional<InputStream> stream = resources.getResource("assets", fileId);
                if (stream.isPresent()) return stream.get();
            } catch (Exception ignored) {}
        }
        String cpPath = fileId.getResourcePath("assets");
        InputStream s = Thread.currentThread()
                .getContextClassLoader().getResourceAsStream(cpPath);
        if (s != null) return s;
        return BlockModelLoader.class.getClassLoader().getResourceAsStream(cpPath);
    }
}
