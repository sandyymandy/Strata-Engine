package engine.strata.core.world.block;

import engine.helios.physics.jolt.PhysicsMaterialType;
import engine.strata.api.registry.Identifier;
import engine.strata.core.registries.BlockRegistry;

// ===============================================================
// Block
// ===============================================================

/**
 * An immutable block type definition.
 *
 * <p>Blocks are lightweight, shared, immutable descriptors registered once in
 * {@link BlockRegistry}. The world stores only a compact numeric id per voxel (assigned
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
    private final Identifier modelId;
    private BlockMaterial material;
    private final boolean fullBlock;
    private final boolean collidable;
    private final PhysicsMaterialType physicsMaterial;

    private short numericId = -1;

    // ===============================================================
    // Construction
    // ===============================================================

    public Block(Identifier id, BlockMaterial material, boolean fullBlock, boolean collidable) {
        this(id, null, material, fullBlock, collidable, PhysicsMaterialType.SOLID);
    }

    /**
     * Convenience constructor defaulting the physics material to
     * {@link PhysicsMaterialType#SOLID}.
     *
     * @param id         the block identifier.
     * @param modelId    the JSON model identifier, or {@code null} to default to
     *                   {@code id}.
     * @param material   the initial material, usually {@code null} until models
     *                   are resolved at bake time.
     * @param fullBlock  whether the block occludes neighbour faces.
     * @param collidable whether the block participates in collision.
     */
    public Block(Identifier id, Identifier modelId, BlockMaterial material,
                 boolean fullBlock, boolean collidable) {
        this(id, modelId, material, fullBlock, collidable, PhysicsMaterialType.SOLID);
    }

    /**
     * @param id              the block identifier.
     * @param modelId         the JSON model identifier, or {@code null} to
     *                        default to {@code id} (so {@code strata:stone} loads
     *                        {@code assets/strata/models/block/stone.json}).
     * @param material        the initial material, usually {@code null} until
     *                        models are resolved at bake time.
     * @param fullBlock       whether the block occludes neighbour faces.
     * @param collidable      whether the block participates in collision.
     * @param physicsMaterial the surface physics behaviour (friction,
     *                        restitution, damping) this block exposes to the
     *                        Jolt simulation.
     */
    public Block(Identifier id, Identifier modelId, BlockMaterial material,
                 boolean fullBlock, boolean collidable, PhysicsMaterialType physicsMaterial) {
        this.id = id;
        this.modelId = modelId;
        this.material = material;
        this.fullBlock = fullBlock;
        this.collidable = collidable;
        this.physicsMaterial = physicsMaterial != null ? physicsMaterial : PhysicsMaterialType.SOLID;
    }

    // ===============================================================
    // Registry Identity
    // ===============================================================

    /** @return the namespaced identifier of this block. */
    public Identifier getId() {
        return id;
    }

    /**
     * @return the compact numeric id used by chunk storage, assigned by the
     *         registry; {@code -1} until registered.
     */
    public short getNumericId() {
        return numericId;
    }

    /**
     * Assigns the numeric id. Called only by {@link BlockRegistry} during registration.
     *
     * @param numericId the id to assign.
     * @throws IllegalStateException if already assigned.
     */
    public void assignNumericId(short numericId) {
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
     *         for non-rendered blocks such as air, or before models are resolved.
     */
    public BlockMaterial getMaterial() {
        return material;
    }

    /**
     * @return the model identifier for this block, defaulting to the block's own
     *         id so {@code strata:stone} resolves {@code stone.json}.
     */
    public Identifier getModelId() {
        return modelId != null ? modelId : id;
    }

    /**
     * Assigns the per-face material resolved from this block's model. Called once
     * during material baking, after the resource system is available.
     *
     * @param material the resolved material.
     */
    public void setMaterial(BlockMaterial material) {
        this.material = material;
    }

    /** @return {@code true} if this block occludes neighbour faces (culling). */
    public boolean isFullBlock() {
        return fullBlock;
    }

    /** @return {@code true} if the block participates in collision. */
    public boolean isCollidable() {
        return collidable;
    }

    /**
     * @return the surface physics behaviour this block exposes to the Jolt
     *         simulation (friction, restitution, and damping); never
     *         {@code null}, defaulting to {@link PhysicsMaterialType#SOLID}.
     */
    public PhysicsMaterialType getPhysicsMaterial() {
        return physicsMaterial;
    }
}
