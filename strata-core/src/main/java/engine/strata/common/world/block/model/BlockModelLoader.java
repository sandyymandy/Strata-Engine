package engine.strata.common.world.block.model;

import engine.strata.api.content.Content;
import engine.strata.api.data.DataContainer;
import engine.strata.api.data.DataJson;
import engine.strata.api.data.DataList;
import engine.strata.api.data.DataType;
import engine.strata.api.data.schema.DataKind;
import engine.strata.api.data.schema.DataSchema;
import engine.strata.api.registry.Identifier;
import engine.strata.common.asset.AssetVersion;
import engine.strata.common.asset.CoreContent;
import engine.strata.common.util.CoreLogger;
import engine.strata.common.world.block.FaceMaterial;
import org.apache.logging.log4j.Logger;
import org.joml.Vector3f;

import java.io.InputStream;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

// ===============================================================
// BlockModelLoader
// ===============================================================

/**
 * Loads, caches, and resolves block models from JSON assets.
 *
 * <h2>Material variable format</h2>
 * Each entry in the {@code "textures"} object is now a PBR material
 * definition that maps directly to a {@link FaceMaterial}:
 *
 * <pre>
 * "textures": {
 *   "top": {
 *     "albedo":    "strata:textures/blocks/grass/top",
 *     "roughness": 0.3,
 *     "metallic":  0.0,
 *     "normals":   "strata:textures/blocks/grass/top_normal",
 *     "height":    "strata:textures/blocks/grass/top_height",
 *     "emission":  "strata:textures/blocks/grass/top_emission"
 *   },
 *   "bottom": { "albedo": "strata:textures/blocks/dirt/all" }
 * }
 * </pre>
 *
 * Omitting a channel sets its factor to {@code 0.0}. A plain string value
 * ({@code "all": "strata:textures/blocks/stone/all"}) is accepted for backwards
 * compatibility with archetype parents and produces an albedo-only material.
 * Alias references ({@code "particle": "#top"}) work as before.
 *
 * <h2>Load priority</h2>
 * For every identifier the loader first tries the resource manager (addon
 * packs), then falls back to the context class loader (covers core's own
 * built-in assets in both dev and production without manifest changes).
 *
 * <h2>Built-in archetype fallbacks</h2>
 * Code-generated archetypes are used when no JSON file is found:
 * {@code strata:cube}, {@code strata:cube_all}, {@code strata:cube_bottom_top},
 * {@code strata:air}.
 */
public class BlockModelLoader {

    private static final Logger LOGGER = CoreLogger.get(BlockModelLoader.class);

    /**
     * Asset sub-folder every block model is resolved from, so that
     * {@code strata:stone} loads {@code assets/strata/models/blocks/stone.json}.
     */
    private static final String MODEL_ROOT = "models/blocks/";

    /**
     * What the toolkit called {@code format_version} in every other file it writes.
     *
     * <p>Read for as long as files carrying it exist, and warned about, because one
     * standard means one spelling. The toolkit writes the standard key now.
     */
    private static final String LEGACY_VERSION_KEY = "strata_format_version";

    private static final String MISSING_TEXTURE = "strata:textures/blocks/missing";

    /**
     * One face of one element.
     *
     * <p>{@code material} is written by the toolkit and not read here: a face's material
     * is resolved from the variable {@code texture} names, and reading both would be two
     * answers to one question. It is declared so the schema describes the file that is
     * actually on disk.
     */
    private static final DataSchema FACE = DataSchema.of("face")
            .text("texture", "#missing")
            .optionalText("material")
            .optionalText("cullface")
            .whole("rotation", 0)
            .optionalList("uv", DataKind.NUMBER)
            .optionalWhole("tintindex")
            .build();

    private static final DataSchema ELEMENT = DataSchema.of("element")
            .list("from", DataKind.NUMBER)
            .list("to", DataKind.NUMBER)
            .optionalMap("faces", FACE)
            .optionalText("name")
            .any("rotation")
            .build();

    /**
     * A block model.
     *
     * <p>{@code materials} is declared as anything because it is genuinely two things: a
     * name pointing at a companion {@code .strmat}, or an inline object of material
     * entries. {@code textures} is the older plain-string form the built-in archetypes
     * still use. The rest are authoring fields the toolkit round-trips and the engine
     * carries without reading.
     */
    /** The shape of a block model, declared once and used by the content type too. */
    public static final DataSchema SCHEMA = DataSchema.of("block model")
            .version(AssetVersion.PROP_MODEL, LEGACY_VERSION_KEY)
            .optionalText("parent")
            .any("materials")
            .any("textures")
            .optionalList("elements", ELEMENT)
            .any("strata_type")
            .any("id")
            .any("credit")
            .any("texture_size")
            .any("display")
            .build();

    /**
     * Far corner of a full-block cube in model space.
     *
     * <p>Read fresh on each use rather than shared, because
     * {@link BlockModel.Element} keeps the {@link Vector3f} it is handed and
     * JOML vectors are mutable — a shared instance would let one element's
     * geometry be rewritten through another's.
     */
    private static Vector3f fullBlockCorner() {
        float m = BlockModel.MODEL_SPACE_UNITS;
        return new Vector3f(m, m, m);
    }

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
        LOGGER.info("Cleared.");
    }

    public int getCachedModelCount() { return resolvedCache.size(); }

    // ===============================================================
    // Raw loading
    // ===============================================================

    private void loadRaw(Identifier modelId) {
        Identifier fileId = Identifier.of(modelId.namespace,
                MODEL_ROOT + modelId.path + ".json");
        Optional<BlockModel> fromData = Content.get(CoreContent.BLOCK_MODELS, modelId);
        if (fromData.isPresent()) {
            modelCache.put(modelId, fromData.get());
            LOGGER.debug("{} (disk)", modelId);
            return;
        }

        BlockModel builtin = getBuiltInModel(modelId);
        if (builtin != null) {
            LOGGER.debug("{} (builtin)", modelId);
            modelCache.put(modelId, builtin);
            return;
        }

        LOGGER.warn("Model not found: {} — using fallback", modelId);
        modelCache.put(modelId, makeMissingModel(modelId));
    }

    // ===============================================================
    // Parsing
    // ===============================================================

    /**
     * Reads one validated model file.
     *
     * <p>Handed to {@link CoreContent#BLOCK_MODELS}: finding the file, parsing it and
     * judging its shape belong to the content index, and what is left here is what a
     * model means.
     *
     * @param id   the model's identifier.
     * @param file the validated file.
     * @return the model, unresolved - parents and material references are followed later.
     */
    public static BlockModel readModel(Identifier id, DataContainer file) {
        if (file.contains(LEGACY_VERSION_KEY)) {
            LOGGER.warn("{} carries \"{}\"; the field is called \"{}\" in every other "
                    + "authored format, and re-exporting will write it", id,
                    LEGACY_VERSION_KEY, DataSchema.VERSION_KEY);
        }
        for (String key : SCHEMA.unknown(file)) {
            LOGGER.warn("{} declares '{}', which no version of this format reads", id, key);
        }
        return build(id, file);
    }

    private static BlockModel build(Identifier id, DataContainer file) {
        BlockModel.Builder builder = BlockModel.builder().id(id);

        if (file.contains("parent")) {
            builder.parent(parseModelRef(file.getString("parent")));
        }

        readMaterials(file, builder);

        if (file.contains("elements")) {
            DataList elements = file.getList("elements");
            for (int i = 0; i < elements.size(); i++) {
                builder.addElement(readElement(elements.getCompound(i)));
            }
        }

        return builder.build();
    }

    /**
     * Materials arrive one of three ways, and the shape of the value says which.
     *
     * <ul>
     *   <li>A name: the companion {@code .strmat}, loaded during resolution.</li>
     *   <li>An object of entries: materials written inline.</li>
     *   <li>{@code textures}, the older plain-string form the built-in archetypes and
     *       their children still use, where a value is a texture or an alias.</li>
     * </ul>
     */
    private static void readMaterials(DataContainer file, BlockModel.Builder builder) {
        if (file.contains("materials")) {
            if (file.typeOf("materials") == DataType.STRING) {
                builder.materialsRef(Identifier.of(file.getString("materials")));
                return;
            }
            DataContainer inline = file.getCompound("materials");
            for (String variable : inline.keys()) {
                if (DataContainer.isReserved(variable)) {
                    continue;
                }
                if (inline.typeOf(variable) == DataType.COMPOUND) {
                    builder.material(variable, readMaterial(inline.getCompound(variable)));
                } else {
                    builder.materialRaw(variable, inline.getString(variable));
                }
            }
            return;
        }

        if (file.contains("textures")) {
            DataContainer textures = file.getCompound("textures");
            for (String variable : textures.keys()) {
                if (!DataContainer.isReserved(variable)) {
                    builder.materialRaw(variable, textures.getString(variable));
                }
            }
        }
    }

    /**
     * Reads an inline PBR material.
     *
     * <p>The defaults here are the model's own and differ from a {@code .strmat}'s: an
     * inline material that names no roughness is terrain, and 0.85 is what terrain looks
     * like. A channel omitted entirely is a constant zero rather than absent, because a
     * face has to sample something.
     */
    private static FaceMaterial readMaterial(DataContainer material) {
        Identifier albedo = material.contains("albedo")
                ? Identifier.of(material.getString("albedo"))
                : Identifier.of(MISSING_TEXTURE);

        FaceMaterial.Builder builder = new FaceMaterial.Builder(albedo);
        readChannel(material, "roughness", 0.85f, builder::roughness);
        readChannel(material, "metallic",  0.0f,  builder::metallic);
        readChannel(material, "normals",   0.0f,  builder::normal);
        readChannel(material, "emission",  0.0f,  builder::emissive);

        if (material.contains("height")) {
            builder.height(Identifier.of(material.getString("height")));
        }
        return builder.build();
    }

    /**
     * A channel is a constant when it is a number and a texture when it is a name. Which
     * one is decided by what the file wrote, which is why the schema calls the field
     * anything and the decision is made here.
     */
    private static void readChannel(DataContainer material, String key, float absent,
                                    Consumer<FaceMaterial.Channel> into) {
        if (!material.contains(key)) {
            into.accept(FaceMaterial.Channel.constant(absent));
            return;
        }
        if (material.typeOf(key) == DataType.STRING) {
            into.accept(FaceMaterial.Channel.texture(
                    Identifier.of(material.getString(key))));
        } else {
            into.accept(FaceMaterial.Channel.constant((float) material.getDouble(key)));
        }
    }

    private static BlockModel.Element readElement(DataContainer element) {
        Map<BlockModel.Face, BlockModel.FaceData> faces =
                new EnumMap<>(BlockModel.Face.class);

        if (element.contains("faces")) {
            DataContainer declared = element.getCompound("faces");
            for (String name : declared.keys()) {
                if (DataContainer.isReserved(name)) {
                    continue;
                }
                BlockModel.Face face = BlockModel.Face.fromString(name);
                if (face != null) {
                    faces.put(face, readFace(declared.getCompound(name)));
                }
            }
        }

        return new BlockModel.Element(
                readVec3(element.getList("from")),
                readVec3(element.getList("to")),
                faces);
    }

    private static BlockModel.FaceData readFace(DataContainer face) {
        BlockModel.Face cullface = face.contains("cullface")
                ? BlockModel.Face.fromString(face.getString("cullface"))
                : null;

        float[] uv = null;
        if (face.contains("uv")) {
            DataList declared = face.getList("uv");
            uv = new float[] {
                    (float) declared.getDouble(0), (float) declared.getDouble(1),
                    (float) declared.getDouble(2), (float) declared.getDouble(3) };
        }

        return new BlockModel.FaceData(
                face.getString("texture"), null, cullface, face.getInt("rotation"), uv);
    }

    private static Vector3f readVec3(DataList values) {
        return new Vector3f((float) values.getDouble(0),
                (float) values.getDouble(1),
                (float) values.getDouble(2));
    }

    private static Identifier parseModelRef(String ref) {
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
                        new HashMap<>(strmatMaterials);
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
                        new Vector3f(0,0,0), fullBlockCorner(), faces))
                .build();
    }

    private BlockModel makeCubeAll(Identifier id) {
        return BlockModel.builder()
                .id(id)
                .addElement(new BlockModel.Element(
                        new Vector3f(0,0,0), fullBlockCorner(), allFaces("#all")))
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
                        new Vector3f(0,0,0), fullBlockCorner(), faces))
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
                List.of(
                        new BlockModel.Element(
                                new Vector3f(0,0,0), fullBlockCorner(), faces)),
                mats, Map.of(), null, true);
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

}
