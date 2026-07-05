package engine.strata.core.world.block;

import engine.strata.api.registry.Identifier;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;

// ===============================================================
// Blocks
// ===============================================================

/**
 * The central registry of built-in block types.
 *
 * <p>Registration assigns each block a stable numeric id in declaration order,
 * starting at {@code 0} for {@link #AIR}. Chunk storage keys off these compact
 * ids rather than object references or identifiers, which is what allows a
 * uniform 32³ subchunk to collapse to a single {@code short}.
 *
 * <p>Lookup by numeric id is an array index, so the meshing thread &mdash; which
 * resolves an id to a block for every visible voxel &mdash; pays no hashing or
 * boxing cost on the hot path.
 */
public final class Blocks {

    private static final List<Block> BY_NUMERIC_ID = new ArrayList<>();

    private Blocks() {
    }

    // ===============================================================
    // Built-in Blocks
    // ===============================================================

    /** Empty space. Numeric id {@code 0}; never meshed or collided. */
    public static final Block AIR = register(
            "air", new Vector3f(0.0f, 0.0f, 0.0f), false, false, 0.0f, 1.0f);

    public static final Block STONE = register(
            "stone", new Vector3f(0.55f, 0.55f, 0.57f), true, true, 0.0f, 0.85f);

    public static final Block DIRT = register(
            "dirt", new Vector3f(0.42f, 0.30f, 0.18f), true, true, 0.0f, 0.95f);

    public static final Block GRASS = register(
            "grass", new Vector3f(0.35f, 0.60f, 0.25f), true, true, 0.0f, 0.90f);

    public static final Block STONE_BRICK = register(
            "stone_brick", new Vector3f(0.48f, 0.48f, 0.50f), true, true, 0.0f, 0.80f);

    // ===============================================================
    // Registration
    // ===============================================================

    /**
     * Registers a block, assigning it the next numeric id in declaration order.
     *
     * @param path       the block identifier path within the engine namespace.
     * @param albedo     the flat albedo colour.
     * @param fullBlock  whether the block occludes neighbour faces.
     * @param collidable whether the block collides.
     * @param metallic   the PBR metallic factor.
     * @param roughness  the PBR roughness factor.
     * @return the registered block.
     */
    private static Block register(String path, Vector3f albedo, boolean fullBlock,
                                  boolean collidable, float metallic, float roughness) {
        Block block = new Block(Identifier.of(Identifier.ENGINE_NAMESPACE, path),
                albedo, fullBlock, collidable, metallic, roughness);
        short id = (short) BY_NUMERIC_ID.size();
        block.assignNumericId(id);
        BY_NUMERIC_ID.add(block);
        return block;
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
    public static Block byNumericId(short numericId) {
        if (numericId < 0 || numericId >= BY_NUMERIC_ID.size()) {
            return AIR;
        }
        return BY_NUMERIC_ID.get(numericId);
    }

    /** @return the number of registered blocks. */
    public static int count() {
        return BY_NUMERIC_ID.size();
    }
}
