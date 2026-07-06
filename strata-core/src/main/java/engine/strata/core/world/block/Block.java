package engine.strata.core.world.block;

import engine.strata.api.registry.Identifier;

// ===============================================================
// Block
// ===============================================================

/**
 * An immutable block type definition.
 *
 * <p>Blocks are lightweight, shared, immutable descriptors registered once in
 * {@link Blocks}. The world stores only a compact numeric id per voxel (assigned
 * by the registry), never a reference to this object, which is what keeps the
 * chunk storage footprint small.
 *
 * <p>Until the texture-array pipeline lands, a block's appearance is a flat
 * albedo {@link Vector3f} consumed directly by the deferred geometry pass via
 * per-vertex colour. {@code fullBlock} drives face-culling in the mesher, and
 * {@code collidable} is reserved for the physics pass.
 */
public final class Block {

    private final Identifier id;
    private final BlockMaterial material;
    private final boolean fullBlock;
    private final boolean collidable;

    private short numericId = -1;

    // ===============================================================
    // Construction
    // ===============================================================

    Block(Identifier id, BlockMaterial material, boolean fullBlock, boolean collidable) {
        this.id = id;
        this.material = material;
        this.fullBlock = fullBlock;
        this.collidable = collidable;
    }

    // ===============================================================
    // Registry Identity
    // ===============================================================

    /** @return the namespaced identifier of this block. */
    public Identifier id() {
        return id;
    }

    /**
     * @return the compact numeric id used by chunk storage, assigned by the
     *         registry; {@code -1} until registered.
     */
    public short numericId() {
        return numericId;
    }

    /**
     * Assigns the numeric id. Called only by {@link Blocks} during registration.
     *
     * @param numericId the id to assign.
     * @throws IllegalStateException if already assigned.
     */
    void assignNumericId(short numericId) {
        if (this.numericId != -1) {
            throw new IllegalStateException(
                    "[Block] - Error - Numeric id already assigned for " + id);
        }
        this.numericId = numericId;
    }

    // ===============================================================
    // Appearance & Behaviour
    // ===============================================================

    /**
     * @return the per-face material assignment for this block, or {@code null}
     *         for non-rendered blocks such as air.
     */
    public BlockMaterial material() {
        return material;
    }

    /** @return {@code true} if this block occludes neighbour faces (culling). */
    public boolean isFullBlock() {
        return fullBlock;
    }

    /** @return {@code true} if the block participates in collision. */
    public boolean isCollidable() {
        return collidable;
    }
}
