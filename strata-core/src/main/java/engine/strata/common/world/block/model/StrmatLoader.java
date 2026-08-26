package engine.strata.common.world.block.model;

import engine.strata.api.content.Content;
import engine.strata.api.data.DataContainer;
import engine.strata.api.data.DataFormatException;
import engine.strata.api.data.DataJson;
import engine.strata.api.data.DataType;
import engine.strata.api.data.schema.DataSchema;
import engine.strata.api.registry.Identifier;
import engine.strata.common.asset.AssetVersion;
import engine.strata.common.asset.CoreContent;
import engine.strata.common.util.CoreLogger;
import engine.strata.common.world.block.FaceMaterial;
import org.apache.logging.log4j.Logger;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;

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
 *       "albedo":    "strata:textures/blocks/grass/top",
 *       "roughness": 0.90,
 *       "metallic":  0.0
 *     },
 *     "side": {
 *       "albedo":    "strata:textures/blocks/grass/side",
 *       "roughness": 0.90
 *     },
 *     "bottom": {
 *       "albedo":    "strata:textures/blocks/dirt/all",
 *       "roughness": 0.95
 *     }
 *   }
 * }
 * </pre>
 *
 * <p>The identifier {@code strata:materials/blocks/grass} resolves to
 * {@code assets/strata/materials/blocks/grass.strmat} on the classpath.
 * A missing field in a material entry falls back to the
 * {@link FaceMaterial.Builder} defaults (roughness {@code 0.85}, no height map,
 * all other channels {@code 0.0}).
 */
public final class StrmatLoader {

    private static final Logger LOG = CoreLogger.get(StrmatLoader.class);

    private static final String MISSING_TEXTURE = "strata:textures/blocks/missing";

    /**
     * One material.
     *
     * <p>The four channels are declared as "anything" because they genuinely are two
     * things: a number is a constant across the face, and text is a texture to sample.
     * The schema cannot narrow that to one kind without refusing half the files, and a
     * kind meaning "a number or a name" would exist for this one format.
     */
    private static final DataSchema MATERIAL = DataSchema.of("material")
            .name("albedo", MISSING_TEXTURE)
            .any("roughness")
            .any("metallic")
            .any("normals")
            .any("emission")
            .optionalName("height")
            .build();

    /** The shape of a {@code .strmat}, declared once and used by the content type too. */
    public static final DataSchema SCHEMA = DataSchema.of("strmat")
            .version(AssetVersion.BLOCK_MATERIAL)
            .map("materials", MATERIAL)
            .build();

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
        return Content.get(CoreContent.MATERIALS, id).orElseGet(() -> {
            LOG.warn("Missing {} not found", CoreContent.MATERIALS.fileOf(id));
            return Map.of();
        });
    }

    /** Forgets what was read, so a hot-swap re-reads it from whatever is mounted now. */
    public void clearCache() {
        Content.clear();
    }

    // ===============================================================
    // Disk loading
    // ===============================================================

    /**
     * Reads one material file into its named materials.
     *
     * <p>Handed to {@link CoreContent#MATERIALS} rather than called directly: the content
     * index does the finding, the parsing and the validating, and what is left here is the
     * part that knows what a material means.
     *
     * @param file the validated file.
     * @param id   which material set this is, for the warning about keys nobody reads.
     * @return the materials it declares, by variable name.
     */
    public static Map<String, FaceMaterial> readMaterials(DataContainer file, Identifier id) {
        warnAboutUnknown(SCHEMA, file, id.toString());

        DataContainer materials = file.getCompound("materials");
        Map<String, FaceMaterial> result = new HashMap<>();
        for (String variable : materials.keys()) {
            if (DataContainer.isReserved(variable)) {
                continue;
            }
            DataContainer material = materials.getCompound(variable);
            warnAboutUnknown(MATERIAL, material, id + " (" + variable + ")");
            result.put(variable, readMaterial(material));
        }

        LOG.debug("Loaded {} ({} variable(s))", id, result.size());
        return Collections.unmodifiableMap(result);
    }

    private static void warnAboutUnknown(DataSchema schema, DataContainer data, String source) {
        for (String key : schema.unknown(data)) {
            LOG.warn("{} declares '{}', which no version of this format reads", source, key);
        }
    }

    // ===============================================================
    // Material parsing
    // ===============================================================

    /**
     * Reads one material. Every optional key is present by the time this runs, so there is
     * nothing here but the two questions the schema cannot answer: whether a channel is a
     * constant or a texture, and whether the optional height map was written at all.
     */
    private static FaceMaterial readMaterial(DataContainer material) {
        FaceMaterial.Builder builder = new FaceMaterial.Builder(
                Identifier.of(material.getString("albedo")));

        readChannel(material, "roughness", builder::roughness);
        readChannel(material, "metallic",  builder::metallic);
        readChannel(material, "normals",   builder::normal);
        readChannel(material, "emission",  builder::emissive);

        if (material.contains("height")) {
            builder.height(Identifier.of(material.getString("height")));
        }
        return builder.build();
    }

    /**
     * A channel is a constant when it is a number and a texture when it is a name. The
     * file says which by what it wrote, which is why the schema calls this field anything
     * and the decision is made here.
     */
    private static void readChannel(DataContainer material, String key,
                                    Consumer<FaceMaterial.Channel> into) {
        if (!material.contains(key)) {
            return;
        }
        DataType type = material.typeOf(key);
        if (type == DataType.STRING) {
            into.accept(FaceMaterial.Channel.texture(
                    Identifier.of(material.getString(key))));
        } else {
            into.accept(FaceMaterial.Channel.constant((float) material.getDouble(key)));
        }
    }

}
