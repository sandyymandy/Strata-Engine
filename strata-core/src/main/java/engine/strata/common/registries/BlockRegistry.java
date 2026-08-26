package engine.strata.common.registries;

import engine.helios.physics.material.PhysicsMaterialType;
import engine.strata.api.registry.Identifier;
import engine.strata.common.util.CoreLogger;
import engine.strata.common.world.block.Block;
import engine.strata.common.world.block.Properties;
import engine.strata.common.world.block.behaviour.ConveyorBehaviour;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

// ===============================================================
// Blocks
// ===============================================================

/**
 * The central registry of built-in block types and their materials.
 *
 * <p>Registration assigns each block a stable numeric id in declaration order,
 * starting at {@code 0} for {@link #AIR}. Chunk storage keys off these compact
 * ids, and lookup by id is an array index so the meshing thread pays no hashing
 * cost on the hot path.
 *
 * <p>Each visible block carries a {@code BlockMaterial} assembling one or more
 * shared {@code FaceMaterial} constants across its faces. Following the original
 * engine's model, a face material's albedo is always a texture identifier while
 * the PBR channels are each a texture or a constant. Textures resolve under the
 * addon {@code textures/} root by identifier, falling back to the missing
 * texture when absent.
 */
public final class BlockRegistry {

    /**
     * Internal linear lookup cache to maintain O(1) direct array indexing
     * performance for high-frequency meshing pipeline steps.
     */
    private static final List<Block> BY_NUMERIC_ID = new ArrayList<>();

    private static final Logger LOG = CoreLogger.get(BlockRegistry.class);

    // ===============================================================
    // Built-in Blocks
    // ===============================================================

    /*
     * Blocks no longer hardcode face materials. Each block names a JSON model
     * (defaulting to its own id), resolved to a per-face PBR BlockMaterial during
     * material baking via BlockModelMaterial. A block registered as strata:stone
     * loads assets/strata/models/blocks/stone.json; grass uses the cube_bottom_top
     * archetype so its top, sides, and bottom differ.
     */

    /** Empty space. Numeric id {@code 0}; never meshed or collided. */
    public static final Block AIR = register(
            block("air").modelless().noCollision());

    public static final Block STONE = register(block("stone").fullBlock());

    public static final Block DIRT = register(block("dirt").fullBlock());

    public static final Block GRASS = register(block("grass").fullBlock());

    public static final Block STONE_BRICK = register(block("stone_brick").fullBlock());

    /** A near-frictionless block: entities slide across it. */
    public static final Block ICE = register(block("ice").fullBlock().physics(PhysicsMaterialType.ICE));

    /** A thick, sticky block: entities wade slowly through it. */
    public static final Block HONEY = register(block("honey").fullBlock().physics(PhysicsMaterialType.HONEY));

    /** A springy block: entities bounce off it. */
    public static final Block BOUNCY = register(block("bouncy").fullBlock().physics(PhysicsMaterialType.BOUNCY));

    // ─── Decorative / structural blocks with non-full collision ──────────
    /** Horizontal slab occupying the lower half of a block space. */
    public static final Block SLAB = register(block("slab").collisionFromModel());

    /**
     * Stair block: lower slab + back upper quarter step.
     *
     * <p>Carries a facing property, so one authored model serves all four
     * orientations via the rotations declared in {@code blockstates/stair.json}.
     */
    public static final Block STAIR = register(block("stair").property(Properties.HORIZONTAL_FACING).collisionFromModel());

    /** Thin fence post: narrow column. */
    public static final Block FENCE = register(block("fence").collisionFromModel());

    /** Sign — decorative only; the physical post is too thin to matter. */
    public static final Block SIGN = register(block("sign").noCollision());

    /** Flower / cross — purely decorative, no collision. */
    public static final Block FLOWER = register(block("flower").noCollision());

    /** Torch — small flat base, effectively no player collision. */
    public static final Block TORCH = register(block("torch").noCollision());

    /** Anvil — slightly inset from each side. */
    public static final Block ANVIL = register(block("anvil").collisionFromModel());

    /*
     * New blocks go at the END of this list. Numeric ids are handed out in
     * declaration order and are what chunk storage records per voxel, so inserting
     * above renumbers every block after the insertion point.
     */

    /**
     * Conveyor belt — pushes entities standing on it eastward.
     *
     * <p>The first block with attached behaviour, and the demonstration that a
     * "complex" block needs no per-placement object: the push lives on the type via
     * {@link engine.strata.common.world.block.behaviour.ConveyorBehaviour}, so a belt
     * costs exactly the same as a slab.
     *
     * <p>Reuses the slab model, which is already a half-height cuboid and reads
     * convincingly as a belt surface, so no new asset is needed. Interacting rotates
     * it; the facing is a real property carried by chunk storage.
     */
    public static final Block CONVEYOR = register(
            block("conveyor")
                    .property(engine.strata.common.world.block.Properties.HORIZONTAL_FACING)
                    .collisionFromModel()
                    .behaviour(new ConveyorBehaviour()));

    // ===============================================================
    // Registration
    // ===============================================================

    /**
     * Starts a builder for a block in the engine's own namespace.
     *
     * <p>Materials are deliberately absent here: every block's appearance comes
     * from its JSON model and is filled in by {@link #resolveModels} once the
     * resource system exists, so there is nothing to declare at this point.
     *
     * @param path the block's path within {@link Identifier#ENGINE_NAMESPACE}.
     */
    private static Block.Builder block(String path) {
        return Block.builder(Identifier.ofEngine(path));
    }

    /**
     * Builds the block, assigns its numeric id, and registers it.
     *
     * <p>Numeric ids are handed out in declaration order and are what chunk
     * storage records per voxel, so the field order above is load-bearing: moving
     * a declaration renumbers every block after it.
     *
     * @param builder a configured builder.
     * @return the registered block.
     */
    private static Block register(Block.Builder builder) {
        Block block = builder.build();
        block.assignNumericId((short) BY_NUMERIC_ID.size());
        BY_NUMERIC_ID.add(block);
        return Registries.BLOCK.register(block.getId(), block);
    }

    /**
     * Resolves every registered block's model into a per-face PBR material and
     * assigns it. Called once during boot after the resource system is installed
     * and before any material is baked or chunk meshed. Air and other modelless
     * blocks are skipped.
     *
     * @param loader the block-model loader.
     */
    public static void resolveModels(engine.strata.common.world.block.model.BlockModelLoader loader) {
        /*
         * Assign global block-state ids first. This runs after the loader has frozen
         * the registries, so every block — core's and any addon's — is present and
         * the id space is complete before anything can store an id.
         */
        if (!engine.strata.common.world.block.BlockStates.isBuilt()) {
            engine.strata.common.world.block.BlockStates.build(List.copyOf(BY_NUMERIC_ID));
        }

        /*
         * Resolve a model per state, not per block. A block with no properties has
         * exactly one state and behaves as before; a stair resolves four rotations
         * of one authored model.
         */
        engine.strata.common.world.block.model.BlockStateModelLoader stateModels =
                new engine.strata.common.world.block.model.BlockStateModelLoader(loader);

        int stateCount = 0;
        int modelCollisionCount = 0;
        for (Block block : BY_NUMERIC_ID) {
            /*
             * Skip by declared intent rather than by identity against AIR, so an
             * addon can define its own never-drawn blocks and have them skipped
             * here too.
             */
            if (!block.isRendered()) {
                continue;
            }

            stateCount += stateModels.resolve(block);

            /*
             * Collision is still derived per block, from the default state's model.
             * Per-state collision shapes are a separate concern: they would have to
             * reach the physics voxel streamer, which currently keys off block id.
             */
            if (block.isDeriveCollisionFromModel()) {
                block.resolveCollisionFromModel(block.getDefaultState().getModel());
                modelCollisionCount++;
            }
        }
        LOG.info("Resolved {} states across {} blocks "
                        + "({} model-collision)",
                stateCount, BY_NUMERIC_ID.size(), modelCollisionCount);
    }

    // ===============================================================
    // Lookup
    // ===============================================================

    /**
     * Resolves a block from its numeric id.
     *
     * @param numericId the compact chunk-storage id.
     * @return the block, or {@link #AIR} if the id is out of range.
     */
    public static Block getByNumericId(short numericId) {
        if (numericId < 0 || numericId >= BY_NUMERIC_ID.size()) {
            return AIR;
        }
        return BY_NUMERIC_ID.get(numericId);
    }

    /** @return all registered blocks, in numeric-id order. */
    public static List<Block> getAll() {
        return Collections.unmodifiableList(BY_NUMERIC_ID);
    }

    /** @return the number of registered blocks. */
    public static int getCount() {
        return BY_NUMERIC_ID.size();
    }
}