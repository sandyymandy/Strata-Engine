package engine.strata.core.registries;

import engine.strata.core.util.math.AABB;
import java.util.List;
import engine.strata.api.registry.Identifier;
import engine.strata.api.registry.Registry;
import engine.strata.core.util.CoreLogger;
import engine.strata.core.world.block.Block;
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
 * <p>Each visible block carries a {@link BlockMaterial} assembling one or more
 * shared {@link FaceMaterial} constants across its faces. Following the original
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
     * loads assets/strata/models/block/stone.json; grass uses the cube_bottom_top
     * archetype so its top, sides, and bottom differ.
     */

    /** Empty space. Numeric id {@code 0}; never meshed or collided. */
    public static final Block AIR = registerModelless("air", false, false);

    public static final Block STONE = register("stone", true, true);

    public static final Block DIRT = register("dirt", true, true);

    public static final Block GRASS = register("grass", true, true);

    public static final Block STONE_BRICK = register("stone_brick", true, true);

    /** A near-frictionless block: entities slide across it. */
    public static final Block ICE =
            register("ice", true, true, engine.helios.physics.material.PhysicsMaterialType.ICE);

    /** A thick, sticky block: entities wade slowly through it. */
    public static final Block HONEY =
            register("honey", true, true, engine.helios.physics.material.PhysicsMaterialType.HONEY);

    /** A springy block: entities bounce off it. */
    public static final Block BOUNCY =
            register("bouncy", true, true, engine.helios.physics.material.PhysicsMaterialType.BOUNCY);

    /**
     * A rough, grip-heavy surface: very high friction, no bounce. Entities
     * stop almost immediately when walking on it.
     */
    public static final Block ROUGH =
            register("rough", true, true, engine.helios.physics.material.PhysicsMaterialType.ROUGH);

    // ─── Decorative / structural blocks with non-full collision ──────────
    /** Horizontal slab occupying the lower half of a block space. Collision from model. */
    public static final Block SLAB = registerModelCollision("slab", false, true, null);

    /** Stair block: lower slab + back upper quarter step. Collision from model. */
    public static final Block STAIR = registerModelCollision("stair", false, true, null);

    /** Thin fence post: narrow column. Collision from model. */
    public static final Block FENCE = registerModelCollision("fence", false, true, null);

    /**
     * Sign — decorative only, the physical post is too thin to matter.
     * {@code collidable=false} means the physics system skips it entirely.
     */
    public static final Block SIGN = register("sign", false, false);

    /** Flower / cross — purely decorative, no collision. */
    public static final Block FLOWER = register("flower", false, false);

    /** Torch — small flat base, effectively no player collision. */
    public static final Block TORCH = register("torch", false, false);

    /** Anvil — slightly inset from each side. Collision from model. */
    public static final Block ANVIL = registerModelCollision("anvil", false, true, null);

    // ===============================================================
    // Registration
    // ===============================================================

    /**
     * Registers a rendered block whose material is resolved from its JSON model
     * during baking. The material is left {@code null} here and filled in later
     * by {@link #resolveModels}.
     */
    private static Block register(String path, boolean fullBlock, boolean collidable) {
        return register(path, fullBlock, collidable,
                engine.helios.physics.material.PhysicsMaterialType.SOLID);
    }

    /**
     * Registers a rendered block with an explicit physics surface material.
     * Used for special blocks such as ice and honey whose friction and
     * restitution differ from the default {@link
     * engine.helios.physics.material.PhysicsMaterialType#SOLID} behaviour.
     */
    private static Block register(String path, boolean fullBlock, boolean collidable,
                                  engine.helios.physics.material.PhysicsMaterialType physicsMaterial) {
        Identifier id = Identifier.of(Identifier.ENGINE_NAMESPACE, path);
        Block block = new Block(id, null, null, fullBlock, collidable, physicsMaterial);
        return finishRegister(id, block);
    }

    /**
     * Registers a block with a custom list of block-local collision AABBs, used
     * for non-full-cube shapes such as slabs, stairs, and fences.
     */
    private static Block registerWithShape(String path, boolean fullBlock, boolean collidable,
                                           engine.helios.physics.material.PhysicsMaterialType physicsMaterial,
                                           List<AABB> collisionBoxes) {
        Identifier id = Identifier.of(Identifier.ENGINE_NAMESPACE, path);
        Block block = new Block(id, null, null, fullBlock, collidable,
                physicsMaterial != null ? physicsMaterial : engine.helios.physics.material.PhysicsMaterialType.SOLID,
                collisionBoxes);
        return finishRegister(id, block);
    }

    /**
     * Registers a block whose collision boxes will be derived from its visual
     * model elements at {@link #resolveModels} time. Until then the block uses
     * its default (full unit cube for collidable blocks). Use this for any block
     * whose shape is not a plain full cube — slabs, stairs, fences, anvils — so
     * the collision geometry stays in sync with the visual model automatically.
     */
    private static Block registerModelCollision(String path, boolean fullBlock, boolean collidable,
                                                engine.helios.physics.material.PhysicsMaterialType physicsMaterial) {
        Identifier id = Identifier.of(Identifier.ENGINE_NAMESPACE, path);
        Block block = new Block(id, null, null, fullBlock, collidable,
                physicsMaterial != null ? physicsMaterial : engine.helios.physics.material.PhysicsMaterialType.SOLID,
                true /* deriveCollisionFromModel */);
        return finishRegister(id, block);
    }

    /** Registers a non-rendered block (no model, no material), such as air. */
    private static Block registerModelless(String path, boolean fullBlock, boolean collidable) {
        Identifier id = Identifier.of(Identifier.ENGINE_NAMESPACE, path);
        Block block = new Block(id, null, fullBlock, collidable);
        return finishRegister(id, block);
    }

    private static Block finishRegister(Identifier id, Block block) {
        short numericId = (short) BY_NUMERIC_ID.size();
        block.assignNumericId(numericId);
        BY_NUMERIC_ID.add(block);
        return Registry.register(Registries.BLOCK, id, block);
    }

    /**
     * Resolves every registered block's model into a per-face PBR material and
     * assigns it. Called once during boot after the resource system is installed
     * and before any material is baked or chunk meshed. Air and other modelless
     * blocks are skipped.
     *
     * @param loader the block-model loader.
     */
    public static void resolveModels(engine.strata.core.world.block.model.BlockModelLoader loader) {
        int modelCollisionCount = 0;
        for (Block block : BY_NUMERIC_ID) {
            if (block == AIR) {
                continue;
            }
            var model = loader.loadModel(block.getModelId());
            block.setResolvedModel(model);
            block.setMaterial(
                    engine.strata.core.world.block.model.BlockModelMaterial.fromModel(model));
            /*
             * Derive per-block collision boxes from the model's element geometry
             * for blocks registered with registerModelCollision(). Each element's
             * from/to in 0-16 model space is converted to 0-1 block-local space.
             */
            if (block.isDeriveCollisionFromModel()) {
                block.resolveCollisionFromModel(model);
                modelCollisionCount++;
            }
        }
        LOG.info("[BlockRegistry] - Models - Resolved materials for {} blocks ({} model-collision)",
                BY_NUMERIC_ID.size(), modelCollisionCount);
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