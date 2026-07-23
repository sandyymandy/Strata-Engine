package engine.strata.core.world.block;

import engine.helios.physics.material.PhysicsMaterialType;
import engine.strata.core.util.math.AABB;
import java.util.List;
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
    /** The fully resolved model, set by {@code BlockRegistry.resolveModels()}. */
    private engine.strata.core.world.block.model.BlockModel resolvedModel;
    private final boolean fullBlock;
    private final boolean collidable;
    private final PhysicsMaterialType physicsMaterial;
    private List<AABB> collisionBoxes;
    private final boolean deriveCollisionFromModel;

    private short numericId = -1;

    // ===============================================================
    // Construction
    // ===============================================================

    public Block(Identifier id, BlockMaterial material, boolean fullBlock, boolean collidable) {
        this(id, null, material, fullBlock, collidable, PhysicsMaterialType.SOLID, null);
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
        this(id, modelId, material, fullBlock, collidable, PhysicsMaterialType.SOLID, null);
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
        this(id, modelId, material, fullBlock, collidable, physicsMaterial, null);
    }

    /**
     * Full constructor accepting a custom list of collision boxes in block-local
     * space (each coordinate in [0,1]). Pass {@code null} to use the default
     * (full unit cube for collidable blocks, empty for non-collidable).
     */
    public Block(Identifier id, Identifier modelId, BlockMaterial material,
                 boolean fullBlock, boolean collidable, PhysicsMaterialType physicsMaterial,
                 List<AABB> collisionBoxes) {
        this.id = id;
        this.modelId = modelId;
        this.material = material;
        this.fullBlock = fullBlock;
        this.collidable = collidable;
        this.physicsMaterial = physicsMaterial != null ? physicsMaterial : PhysicsMaterialType.SOLID;
        if (collisionBoxes != null) {
            this.collisionBoxes = List.copyOf(collisionBoxes);
        } else if (collidable) {
            this.collisionBoxes = List.of(new AABB(0, 0, 0, 1, 1, 1));
        } else {
            this.collisionBoxes = List.of();
        }
        this.deriveCollisionFromModel = false;
    }

    /**
     * Creates a block whose collision boxes are derived from its visual model
     * elements at {@link engine.strata.core.registries.BlockRegistry#resolveModels} time.
     * Until resolution the block temporarily uses the default (full cube for
     * collidable, empty for non-collidable); after resolution it carries the
     * exact AABBs from the model's {@code elements} array.
     */
    public Block(Identifier id, Identifier modelId, BlockMaterial material,
                 boolean fullBlock, boolean collidable, PhysicsMaterialType physicsMaterial,
                 boolean deriveCollisionFromModel) {
        this.id = id;
        this.modelId = modelId;
        this.material = material;
        this.fullBlock = fullBlock;
        this.collidable = collidable;
        this.physicsMaterial = physicsMaterial != null ? physicsMaterial : PhysicsMaterialType.SOLID;
        this.collisionBoxes = collidable
                ? List.of(new AABB(0, 0, 0, 1, 1, 1))
                : List.of();
        this.deriveCollisionFromModel = deriveCollisionFromModel;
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
    /**
     * @return the fully resolved {@link engine.strata.core.world.block.model.BlockModel},
     *         available after {@code BlockRegistry.resolveModels()} has run.
     */
    public engine.strata.core.world.block.model.BlockModel getResolvedModel() {
        return resolvedModel;
    }

    /** Called once by {@code BlockRegistry.resolveModels()}. */
    public void setResolvedModel(engine.strata.core.world.block.model.BlockModel model) {
        this.resolvedModel = model;
    }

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
     * @return the list of collision boxes in block-local space (each coordinate
     *         in [0,1]). Empty for non-collidable blocks; one entry of
     *         {@code (0,0,0)→(1,1,1)} for standard full cubes.
     */
    public List<AABB> getCollisionBoxes() {
        return collisionBoxes;
    }

    /**
     * @return {@code true} if this block has exactly one full-unit-cube
     *         collision box — the common case, eligible for greedy box merging.
     */
    public boolean isFullCubeCollision() {
        if (collisionBoxes.size() != 1) return false;
        AABB b = collisionBoxes.get(0);
        return b.getMinX() == 0 && b.getMinY() == 0 && b.getMinZ() == 0
                && b.getMaxX() == 1 && b.getMaxY() == 1 && b.getMaxZ() == 1;
    }

    /** @return {@code true} if this block's collision boxes will be resolved from its model. */
    public boolean isDeriveCollisionFromModel() {
        return deriveCollisionFromModel;
    }

    /**
     * Replaces this block's collision boxes with AABBs derived from the given
     * model's element geometry. Called by
     * {@link engine.strata.core.registries.BlockRegistry#resolveModels} for
     * blocks registered with model-derived collision.
     *
     * <p>If the model has no elements (e.g. an empty archetype), the collision
     * boxes are left at their current value.
     *
     * @param model the resolved block model whose {@code Element} list provides
     *              the geometry.
     */
    public void resolveCollisionFromModel(engine.strata.core.world.block.model.BlockModel model) {
        if (!collidable || model == null) {
            this.collisionBoxes = List.of();
            return;
        }
        java.util.List<AABB> boxes = new java.util.ArrayList<>();
        for (engine.strata.core.world.block.model.BlockModel.Element element : model.getElements()) {
            org.joml.Vector3f from = element.getFrom();
            org.joml.Vector3f to   = element.getTo();
            double minX = Math.min(from.x, to.x) / 16.0;
            double minY = Math.min(from.y, to.y) / 16.0;
            double minZ = Math.min(from.z, to.z) / 16.0;
            double maxX = Math.max(from.x, to.x) / 16.0;
            double maxY = Math.max(from.y, to.y) / 16.0;
            double maxZ = Math.max(from.z, to.z) / 16.0;
            /*
             * Only add boxes with positive volume; degenerate elements
             * (a single point or line) produce no collision geometry.
             */
            if (maxX > minX && maxY > minY && maxZ > minZ) {
                boxes.add(new AABB(minX, minY, minZ, maxX, maxY, maxZ));
            }
        }
        if (!boxes.isEmpty()) {
            this.collisionBoxes = java.util.Collections.unmodifiableList(boxes);
        }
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
