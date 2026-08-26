package engine.strata.common.asset;

import engine.strata.api.content.Content;
import engine.strata.api.content.ContentType;
import engine.strata.api.data.DataContainer;
import engine.strata.api.registry.Identifier;
import engine.strata.common.entity.anim.AnimationGraph;
import engine.strata.common.entity.anim.format.AnimationGraphLoader;
import engine.strata.common.world.block.FaceMaterial;
import engine.strata.common.world.block.model.BlockModel;
import engine.strata.common.world.block.model.BlockModelLoader;
import engine.strata.common.world.block.model.BlockStateModelLoader;
import engine.strata.common.world.block.model.StrmatLoader;

import java.util.Map;

// ===============================================================
// CoreContent
// ===============================================================

/**
 * The kinds of data-driven content the engine itself declares.
 *
 * <p>One place that says what the engine reads from data, rather than four loaders each
 * knowing only about their own directory. Registering them is what lets anything ask what
 * the packs hold: which materials exist, which models, which graphs &mdash; questions the
 * engine could not answer at all before, because a classloader answers "give me this" and
 * never "what do you have".
 *
 * <p>Each type pairs a directory and an extension with the schema its files are read
 * against and the Java that turns one into an object. That pairing is the whole boundary:
 * data says how many there are and how each is set up, Java says what any of it means.
 */
public final class CoreContent {

    /**
     * Material sets: any {@code .strmat} under {@code assets}.
     *
     * <p>No directory, because a material is named by its whole asset path - a model
     * refers to one as {@code strata:materials/blocks/stone} - where a block model is
     * named {@code strata:stone} and found under a directory. Both conventions are
     * already in the assets, and a third to make them agree would rename the tree.
     */
    public static final ContentType<Map<String, FaceMaterial>> MATERIALS = ContentType.of(
            Identifier.ofEngine("materials"),
            "", ".strmat",
            StrmatLoader.SCHEMA,
            (id, data) -> StrmatLoader.readMaterials(data, id));

    /** Block models: {@code assets/<ns>/models/blocks/**.json}. */
    public static final ContentType<BlockModel> BLOCK_MODELS = ContentType.of(
            Identifier.ofEngine("block_models"),
            "models/blocks", ".json",
            BlockModelLoader.SCHEMA,
            BlockModelLoader::readModel);

    /**
     * Which model each of a block's states uses:
     * {@code assets/<ns>/blockstates/**.json}.
     *
     * <p>The only type whose entry is the file itself rather than something decoded from
     * it, and honestly so: what a variant key means depends on the block's properties, so
     * the file cannot be understood without a block in hand. What content offers here is
     * the validated file and the knowledge that it exists.
     */
    public static final ContentType<DataContainer> BLOCK_STATES = ContentType.of(
            Identifier.ofEngine("block_states"),
            "blockstates", ".json",
            BlockStateModelLoader.SCHEMA,
            (id, data) -> data);

    /** Animation state machines: {@code assets/<ns>/animations/entities/**.stranimgraph}. */
    public static final ContentType<AnimationGraph> ANIMATION_GRAPHS = ContentType.of(
            Identifier.ofEngine("animation_graphs"),
            "animations/entities", ".stranimgraph",
            AnimationGraphLoader.SCHEMA,
            (id, data) -> AnimationGraphLoader.read(data, id.toString()));

    private CoreContent() {
    }

    /**
     * Declares all of them. Called during core's initialisation, before the resource
     * system is asked anything, so nothing can be listed before the engine has said what
     * kinds of thing exist.
     */
    public static void register() {
        Content.register(MATERIALS);
        Content.register(BLOCK_MODELS);
        Content.register(BLOCK_STATES);
        Content.register(ANIMATION_GRAPHS);
    }
}
