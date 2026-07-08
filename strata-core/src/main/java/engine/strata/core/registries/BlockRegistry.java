package engine.strata.core.registries;

import engine.strata.api.registry.Identifier;
import engine.strata.api.registry.Registry;
import engine.strata.core.util.CoreLogger;
import engine.strata.core.world.block.Block;
import engine.strata.core.world.block.BlockMaterial;
import engine.strata.core.world.block.FaceMaterial;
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

    private static final Logger LOG = CoreLogger.get(EntityRegistry.class);

    // ===============================================================
    // Face Materials
    // ===============================================================

    /**
     * Builds a block-texture identifier under the {@code textures/blocks} asset
     * path. An identifier {@code strata:textures/blocks/stone} resolves to
     * {@code assets/strata/textures/blocks/stone.png} through the bindless
     * texture table's {@code assets} root.
     */
    private static Identifier tex(String block) {
        return Identifier.of(Identifier.ENGINE_NAMESPACE, "textures/blocks/" + block);
    }

    private static final FaceMaterial STONE_MAT = new FaceMaterial.Builder(tex("stone"))
            .roughness(FaceMaterial.Channel.constant(0.85f))
            .build();

    private static final FaceMaterial DIRT_MAT = new FaceMaterial.Builder(tex("dirt"))
            .roughness(FaceMaterial.Channel.constant(0.95f))
            .build();

    private static final FaceMaterial GRASS_TOP_MAT = new FaceMaterial.Builder(tex("grass_top"))
            .roughness(FaceMaterial.Channel.constant(0.90f))
            .build();

    private static final FaceMaterial GRASS_SIDE_MAT = new FaceMaterial.Builder(tex("grass_side"))
            .roughness(FaceMaterial.Channel.constant(0.90f))
            .build();

    private static final FaceMaterial STONE_BRICK_MAT = new FaceMaterial.Builder(tex("stone_brick"))
            .roughness(FaceMaterial.Channel.constant(0.80f))
            .build();

    // ===============================================================
    // Built-in Blocks
    // ===============================================================

    /** Empty space. Numeric id {@code 0}; never meshed or collided. */
    public static final Block AIR = register("air", null, false, false);

    public static final Block STONE = register(
            "stone", BlockMaterial.uniform(STONE_MAT), true, true);

    public static final Block DIRT = register(
            "dirt", BlockMaterial.uniform(DIRT_MAT), true, true);

    public static final Block GRASS = register(
            "grass", BlockMaterial.topSideBottom(GRASS_TOP_MAT, GRASS_SIDE_MAT, DIRT_MAT), true, true);

    public static final Block STONE_BRICK = register(
            "stone_brick", BlockMaterial.uniform(STONE_BRICK_MAT), true, true);

    // ===============================================================
    // Registration
    // ===============================================================

    private static Block register(String path, BlockMaterial material,
                                  boolean fullBlock, boolean collidable) {
        Identifier id = Identifier.of(Identifier.ENGINE_NAMESPACE, path);
        Block block = new Block(id, material, fullBlock, collidable);

        // 1. Compute and assign the low-overhead primitive tracker ID
        short numericId = (short) BY_NUMERIC_ID.size();
        block.assignNumericId(numericId);
        BY_NUMERIC_ID.add(block);

        // 2. Publish instance data securely to the static global registration layer
        return Registry.register(Registries.BLOCK, id, block);
    }

    public static void registerBlocks() {
        LOG.info("Registering Entities");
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