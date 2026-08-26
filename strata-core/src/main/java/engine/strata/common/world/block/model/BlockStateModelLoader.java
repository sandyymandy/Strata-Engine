package engine.strata.common.world.block.model;

import engine.strata.api.content.Content;
import engine.strata.api.data.DataContainer;
import engine.strata.api.data.schema.DataSchema;
import engine.strata.api.registry.Identifier;
import engine.strata.api.state.Property;
import engine.strata.common.asset.CoreContent;
import engine.strata.common.util.CoreLogger;
import engine.strata.common.world.block.Block;
import engine.strata.common.world.block.BlockState;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

// ===============================================================
// BlockStateModelLoader
// ===============================================================

/**
 * Chooses which model each of a block's states renders as.
 *
 * <p>A block with properties needs a different model per orientation or variant,
 * and hard-coding that mapping would put content decisions in Java. Instead an
 * optional data file at {@code assets/{namespace}/blockstates/{path}.json} maps
 * property combinations onto a model and a rotation:
 *
 * <pre>
 * {
 *   "variants": {
 *     "facing=north": { "model": "strata:stair" },
 *     "facing=east":  { "model": "strata:stair", "y": 90 },
 *     "facing=south": { "model": "strata:stair", "y": 180 },
 *     "facing=west":  { "model": "strata:stair", "y": 270 }
 *   }
 * }
 * </pre>
 *
 * <p>Because rotation is applied to the geometry, one authored model covers every
 * facing. A block with no properties needs only the empty key:
 * {@code "variants": { "": { "model": "strata:stone" } }}.
 *
 * <p>The file is entirely optional. Without one, every state resolves to the
 * block's own model exactly as before, so no existing block needs an asset it did
 * not already have.
 */
public final class BlockStateModelLoader {

    private static final Logger LOG = CoreLogger.get(BlockStateModelLoader.class);

    /** One variant: which model, and how far it is turned. */
    private static final DataSchema VARIANT = DataSchema.of("variant")
            .name("model")
            .whole("x", 0)
            .whole("y", 0)
            .build();

    /** The shape of a blockstate file, declared once and used by the content type too. */
    public static final DataSchema SCHEMA = DataSchema.of("blockstate")
            .map("variants", VARIANT)
            .build();

    private final BlockModelLoader modelLoader;

    /**
     * @param modelLoader the loader used to resolve the referenced models.
     */
    public BlockStateModelLoader(BlockModelLoader modelLoader) {
        this.modelLoader = modelLoader;
    }

    // ===============================================================
    // Resolution
    // ===============================================================

    /**
     * Resolves and assigns a model to every state of a block.
     *
     * @param block the block whose states to resolve.
     * @return the number of states that were given a model.
     */
    public int resolve(Block block) {
        List<Variant> variants = loadVariants(block);

        int resolved = 0;
        for (BlockState state : block.getStateDefinition().states()) {
            Variant variant = variants.isEmpty() ? null : firstMatch(variants, state);

            Identifier modelId = variant != null ? variant.modelId : block.getModelId();
            BlockModel model = modelLoader.loadModel(modelId);

            if (variant != null && (variant.xDegrees != 0 || variant.yDegrees != 0)) {
                model = BlockModelRotation.rotate(model, variant.xDegrees, variant.yDegrees);
            }

            state.assignModel(model);
            resolved++;
        }
        return resolved;
    }

    /**
     * Returns the first variant whose conditions all hold for the state.
     *
     * <p>First match rather than best match, so the file reads top to bottom like a
     * rule list and a trailing catch-all entry with an empty key behaves as the
     * default.
     */
    private Variant firstMatch(List<Variant> variants, BlockState state) {
        for (Variant variant : variants) {
            if (variant.matches(state)) {
                return variant;
            }
        }
        LOG.warn("No variant matches {}; using the block's own model",
                state);
        return null;
    }

    // ===============================================================
    // Loading
    // ===============================================================

    private List<Variant> loadVariants(Block block) {
        Identifier blockId = block.getId();

        /*
         * No file is the normal case for a block with no properties: its single state
         * simply uses the block's own model.
         */
        Optional<DataContainer> declared = Content.get(CoreContent.BLOCK_STATES, blockId);
        if (declared.isEmpty()) {
            return List.of();
        }

        DataContainer file = declared.get();
        for (String key : SCHEMA.unknown(file)) {
            LOG.warn("{} declares '{}', which no version of this format reads", blockId, key);
        }

        DataContainer variantsById = file.getCompound("variants");
        List<Variant> variants = new ArrayList<>();
        for (String key : variantsById.keys()) {
            if (DataContainer.isReserved(key)) {
                continue;
            }
            Variant variant = readVariant(block, key, variantsById.getCompound(key), blockId);
            if (variant != null) {
                variants.add(variant);
            }
        }
        LOG.debug("Loaded {} ({} variant(s))", blockId, variants.size());
        return variants;
    }

    /**
     * Reads one {@code "facing=north": { "model": ..., "x": ..., "y": ... }} entry.
     *
     * <p>The entry's shape is the schema's to judge, so what is left is the part it
     * cannot: the key is a list of conditions written as text, and whether those
     * conditions name properties depends on the block rather than on the file.
     *
     * @return the variant, or {@code null} if its conditions do not apply to this block.
     */
    private Variant readVariant(Block block, String key, DataContainer entry,
                                Identifier blockId) {
        Variant variant = new Variant();
        variant.modelId  = Identifier.of(entry.getString("model"));
        variant.xDegrees = entry.getInt("x");
        variant.yDegrees = entry.getInt("y");

        if (key.isEmpty()) {
            return variant;
        }

        for (String condition : key.split(",")) {
            int equals = condition.indexOf('=');
            if (equals < 0) {
                LOG.warn("Skipped condition '{}' in {} is not name=value",
                        condition, blockId);
                return null;
            }
            String name = condition.substring(0, equals).trim();
            String expected = condition.substring(equals + 1).trim();

            Property<?> property = findProperty(block, name);
            if (property == null) {
                LOG.warn("Skipped {} has no property '{}' (in {})",
                        block.getId(), name, blockId);
                return null;
            }
            variant.conditions.add(new Condition(property, expected));
        }
        return variant;
    }

    private static Property<?> findProperty(Block block, String name) {
        for (Property<?> property : block.getProperties()) {
            if (property.name().equals(name)) {
                return property;
            }
        }
        return null;
    }

    // ===============================================================
    // Variant
    // ===============================================================

    /** One entry of the {@code variants} object. */
    private static final class Variant {
        private Identifier modelId;
        private int xDegrees;
        private int yDegrees;
        private final List<Condition> conditions = new ArrayList<>();

        boolean matches(BlockState state) {
            for (Condition condition : conditions) {
                if (!condition.holds(state)) {
                    return false;
                }
            }
            return true;
        }
    }

    /** A single {@code name=value} requirement. */
    private record Condition(Property<?> property, String expected) {

        @SuppressWarnings({"unchecked", "rawtypes"})
        boolean holds(BlockState state) {
            Comparable<?> actual = state.getValues().get((Property) property);
            return ((Property) property).nameOf(actual).equals(expected);
        }
    }
}
