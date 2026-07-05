package engine.strata.core.world.block;

import engine.strata.api.registry.Identifier;
import org.joml.Vector3f;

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
    private final Vector3f albedo;
    private final boolean fullBlock;
    private final boolean collidable;
    private final float metallic;
    private final float roughness;

    private short numericId = -1;

    // ===============================================================
    // Construction
    // ===============================================================

    Block(Identifier id, Vector3f albedo, boolean fullBlock, boolean collidable,
          float metallic, float roughness) {
        this.id = id;
        this.albedo = new Vector3f(albedo);
        this.fullBlock = fullBlock;
        this.collidable = collidable;
        this.metallic = metallic;
        this.roughness = roughness;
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

    /** @return the flat albedo colour used by the geometry pass. */
    public Vector3f albedo() {
        return albedo;
    }

    /** @return {@code true} if this block occludes neighbour faces (culling). */
    public boolean isFullBlock() {
        return fullBlock;
    }

    /** @return {@code true} if the block participates in collision. */
    public boolean isCollidable() {
        return collidable;
    }

    /** @return the PBR metallic factor for this block's surface. */
    public float metallic() {
        return metallic;
    }

    /** @return the PBR roughness factor for this block's surface. */
    public float roughness() {
        return roughness;
    }
}
