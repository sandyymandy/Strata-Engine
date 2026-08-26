package engine.strata.common.world.block;

import engine.helios.physics.material.PhysicsMaterialType;
import engine.strata.api.registry.Identifier;
import engine.strata.api.state.Property;
import engine.strata.api.state.StateDefinition;
import engine.strata.common.registries.BlockRegistry;
import engine.strata.common.util.math.AABB;
import engine.strata.common.world.block.behaviour.BlockBehaviour;
import engine.strata.common.world.block.model.BlockModel;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * An immutable block type definition — a lightweight shared descriptor registered once in
 * {@link BlockRegistry}. The world stores a compact numeric id per voxel, never a reference
 * to this object, which is what keeps chunk storage small.
 *
 * <p>Appearance is a per-face {@link BlockMaterial}, resolved from the block's model by
 * {@link BlockRegistry#resolveModels} and baked into the bindless material table the
 * deferred geometry pass indexes per vertex. {@code fullBlock} drives face-culling in the
 * mesher; {@code collidable} and the resolved {@link #getCollisionBoxes() collision boxes}
 * drive the physics pass.
 */
public final class Block {

    /** The full unit cube, the collision shape of every ordinary block. */
    private static final AABB UNIT_CUBE = new AABB(0, 0, 0, 1, 1, 1);

    private final Identifier id;
    private final Identifier modelId;
    private final boolean rendered;
    private final boolean fullBlock;
    private final boolean collidable;
    private final PhysicsMaterialType physicsMaterial;
    private final boolean deriveCollisionFromModel;

    private List<AABB> collisionBoxes;

    /**
     * Every state this block can hold, enumerated once from its declared properties. A
     * block with no properties still gets a definition holding one state, so nothing
     * downstream needs a stateless special case.
     */
    private final StateDefinition<Block, BlockState> stateDefinition;

    /**
     * What this block does. Never {@code null} — blocks that declare nothing get
     * {@link BlockBehaviour#NONE}, so no dispatch site needs a null check.
     */
    private final BlockBehaviour behaviour;

    /**
     * Cached {@code behaviour != NONE}. The entity-contact path dispatches per entity per
     * tick, so the common case is a boolean read rather than a reference comparison and a
     * virtual call into an empty method.
     */
    private final boolean hasBehaviour;

    private short numericId = -1;

    // ===============================================================
    // Construction
    // ===============================================================

    private Block(Builder builder) {
        this.id = builder.id;
        this.modelId = builder.modelId;
        this.rendered = builder.rendered;
        this.fullBlock = builder.fullBlock;
        this.collidable = builder.collidable;
        this.physicsMaterial = builder.physicsMaterial;
        this.deriveCollisionFromModel = builder.deriveCollisionFromModel;
        this.behaviour = builder.behaviour;
        this.hasBehaviour = builder.behaviour != BlockBehaviour.NONE;

        /*
         * Material and resolved model stay null until BlockRegistry.resolveModels() runs,
         * which cannot happen before the resource system exists. Collision starts at the
         * declared shape, or the unit cube when it is to be derived from the model later.
         */
        if (builder.collisionBoxes != null) {
            this.collisionBoxes = List.copyOf(builder.collisionBoxes);
        } else if (builder.collidable) {
            this.collisionBoxes = List.of(UNIT_CUBE);
        } else {
            this.collisionBoxes = List.of();
        }

        /*
         * Enumerated here, linked in a second pass: a state's transition table points at
         * its siblings, which do not exist until the whole set has been built.
         */
        this.stateDefinition = StateDefinition.enumerate(
                this, builder.properties, BlockState::new);
        for (BlockState state : stateDefinition.states()) {
            state.linkTransitions(stateDefinition.states());
        }
    }

    /** Begins defining a block, to be registered under {@code id}. */
    public static Builder builder(Identifier id) {
        return new Builder(id);
    }

    // ===============================================================
    // Registry Identity
    // ===============================================================

    /** The namespaced identifier of this block. */
    public Identifier getId() {
        return id;
    }

    /**
     * The compact numeric id chunk storage uses, assigned by the registry; {@code -1} until
     * registered.
     */
    public short getNumericId() {
        return numericId;
    }

    /**
     * Assigns the numeric id, only from {@link BlockRegistry} during registration.
     *
     * @throws IllegalStateException if already assigned.
     */
    public void assignNumericId(short numericId) {
        if (this.numericId != -1) {
            throw new IllegalStateException(
                    "Numeric id already assigned for " + id);
        }
        this.numericId = numericId;
    }

    // ===============================================================
    // Appearance & Behaviour
    // ===============================================================

    /** The resolved model, available once {@code BlockRegistry.resolveModels()} has run. */
    public BlockModel getResolvedModel() {
        return stateDefinition.defaultState().getModel();
    }

    /**
     * The per-face material assignment, or {@code null} for non-rendered blocks such as
     * air, and before models are resolved.
     */
    public BlockMaterial getMaterial() {
        return stateDefinition.defaultState().getMaterial();
    }

    /**
     * The model identifier, defaulting to the block's own id so {@code strata:stone}
     * resolves {@code stone.json}.
     */
    public Identifier getModelId() {
        return modelId != null ? modelId : id;
    }

    /** Whether this block occludes the neighbour faces it hides. */
    public boolean isFullBlock() {
        return fullBlock;
    }

    /** Whether the block participates in collision. */
    public boolean isCollidable() {
        return collidable;
    }

    /**
     * The collision boxes in block-local space, each coordinate in {@code [0,1]}. Empty for
     * non-collidable blocks, one unit cube for ordinary ones.
     */
    public List<AABB> getCollisionBoxes() {
        return collisionBoxes;
    }

    /**
     * Whether this block is exactly one full unit cube — the common case, and the one
     * eligible for greedy box merging.
     */
    public boolean isFullCubeCollision() {
        if (collisionBoxes.size() != 1) return false;
        AABB b = collisionBoxes.get(0);
        return b.getMinX() == 0 && b.getMinY() == 0 && b.getMinZ() == 0
                && b.getMaxX() == 1 && b.getMaxY() == 1 && b.getMaxZ() == 1;
    }

    /** Whether this block's collision boxes are resolved from its model. */
    public boolean isDeriveCollisionFromModel() {
        return deriveCollisionFromModel;
    }

    /**
     * Replaces this block's collision boxes with ones derived from the model's element
     * geometry, called from {@link BlockRegistry#resolveModels}. A model with no elements
     * leaves the boxes at their current value.
     */
    public void resolveCollisionFromModel(BlockModel model) {
        if (!collidable || model == null) {
            this.collisionBoxes = List.of();
            return;
        }
        List<AABB> boxes = new ArrayList<>();
        for (BlockModel.Element element : model.getElements()) {
            Vector3f from = element.getFrom();
            Vector3f to   = element.getTo();
            final double modelUnits = BlockModel.MODEL_SPACE_UNITS;
            double minX = Math.min(from.x, to.x) / modelUnits;
            double minY = Math.min(from.y, to.y) / modelUnits;
            double minZ = Math.min(from.z, to.z) / modelUnits;
            double maxX = Math.max(from.x, to.x) / modelUnits;
            double maxY = Math.max(from.y, to.y) / modelUnits;
            double maxZ = Math.max(from.z, to.z) / modelUnits;
            /* Degenerate elements — a point or a line — produce no collision geometry. */
            if (maxX > minX && maxY > minY && maxZ > minZ) {
                boxes.add(new AABB(minX, minY, minZ, maxX, maxY, maxZ));
            }
        }
        if (!boxes.isEmpty()) {
            this.collisionBoxes = Collections.unmodifiableList(boxes);
        }
    }

    /**
     * The surface behaviour this block exposes to the solver — friction, restitution and
     * damping. Never {@code null}; defaults to {@link PhysicsMaterialType#SOLID}.
     */
    public PhysicsMaterialType getPhysicsMaterial() {
        return physicsMaterial;
    }

    /**
     * Whether this block has a model and material to resolve. False for blocks like air,
     * which occupy a registry slot but are never drawn.
     */
    public boolean isRendered() {
        return rendered;
    }

    // ===============================================================
    // Block States
    // ===============================================================

    /** Every state this block can hold; never empty. */
    public StateDefinition<Block, BlockState> getStateDefinition() {
        return stateDefinition;
    }

    /** The state a freshly placed block takes: every property's first declared value. */
    public BlockState getDefaultState() {
        return stateDefinition.defaultState();
    }

    /** The properties this block declares, in declaration order. */
    public List<Property<?>> getProperties() {
        return stateDefinition.properties();
    }

    // ===============================================================
    // Behaviour
    // ===============================================================

    /** This block's behaviour; never {@code null}, defaulting to {@link BlockBehaviour#NONE}. */
    public BlockBehaviour getBehaviour() {
        return behaviour;
    }

    /**
     * Whether this block declares behaviour of its own. Dispatchers test it before binding
     * a context, so a plain stone block costs one boolean read per entity contact.
     */
    public boolean hasBehaviour() {
        return hasBehaviour;
    }

    // ===============================================================
    // Builder
    // ===============================================================

    /**
     * Fluent builder for {@link Block}. Every option is named, and combinations that
     * contradict each other are rejected at {@link #build()} rather than resolving to
     * whichever happens to be checked first.
     *
     * <p>Defaults describe an ordinary solid cube: rendered, collidable with a unit-cube
     * shape, {@link PhysicsMaterialType#SOLID}, and a model whose identifier matches the
     * block's own.
     *
     * <pre>{@code
     * // A plain cube
     * Block.builder(Identifier.of("strata:stone")).fullBlock().build();
     *
     * // A slippery cube
     * Block.builder(Identifier.of("strata:ice"))
     *      .fullBlock()
     *      .physics(PhysicsMaterialType.ICE)
     *      .build();
     *
     * // A shaped block whose collision follows its model geometry
     * Block.builder(Identifier.of("strata:stair")).collisionFromModel().build();
     *
     * // Air
     * Block.builder(Identifier.of("strata:air")).modelless().noCollision().build();
     * }</pre>
     */
    public static final class Builder {

        private final Identifier id;

        private Identifier modelId;
        private boolean rendered = true;
        private boolean fullBlock = false;
        private boolean collidable = true;
        private PhysicsMaterialType physicsMaterial = PhysicsMaterialType.SOLID;
        private List<AABB> collisionBoxes;
        private boolean deriveCollisionFromModel;

        /** Declared properties, in declaration order — order fixes the state ids. */
        private final List<Property<?>> properties = new ArrayList<>();

        private BlockBehaviour behaviour = BlockBehaviour.NONE;

        private Builder(Identifier id) {
            if (id == null) {
                throw new IllegalArgumentException("Block identifier is required");
            }
            this.id = id;
        }

        /**
         * Overrides the model identifier. Defaults to the block's own id, so
         * {@code strata:stone} loads {@code models/blocks/stone.json} with no
         * declaration needed; set this only to share one model across blocks.
         */
        public Builder model(Identifier modelId) {
            this.modelId = modelId;
            return this;
        }

        /**
         * Declares a property, adding a dimension to this block's state table.
         *
         * <p><b>Declaration order is load-bearing:</b> it fixes the local index of every
         * state, and the first declared value of each property becomes the default state.
         * Reordering properties on an existing block renumbers its states, which is why
         * saves and the protocol address them through a registry snapshot.
         *
         * <p>Every property multiplies the state count. That is cheap — states are
         * enumerated once and cost a dense id, not memory per placement — but a genuinely
         * unbounded value belongs in a block data channel instead.
         *
         * @throws IllegalStateException if the same property is declared twice.
         */
        public Builder property(Property<?> property) {
            if (property == null) {
                throw new IllegalArgumentException(
                        "Property must not be null for " + id);
            }
            if (properties.contains(property)) {
                throw new IllegalStateException(
                        id + " already declares property '"
                        + property.name() + "'");
            }
            for (Property<?> declared : properties) {
                if (declared.name().equals(property.name())) {
                    throw new IllegalStateException(
                            id + " declares two different properties both "
                            + "named '" + property.name() + "'; state lookups would be ambiguous");
                }
            }
            properties.add(property);
            return this;
        }

        /**
         * Marks the block as fully occluding, letting the mesher cull the neighbouring
         * faces it hides. Only correct for shapes that actually fill their voxel: a slab
         * claiming it culls faces that should still be visible.
         */
        public Builder fullBlock() {
            this.fullBlock = true;
            return this;
        }

        /**
         * Attaches behaviour: interaction, placement and break hooks, and per-tick entity
         * contact. The instance is shared by every placement of this block, so it must be
         * stateless and thread-safe — anything mutable belongs in a property or a data
         * channel.
         */
        public Builder behaviour(BlockBehaviour behaviour) {
            if (behaviour == null) {
                throw new IllegalArgumentException(
                        "Behaviour must not be null for " + id
                        + "; omit the call, or pass BlockBehaviour.NONE explicitly");
            }
            this.behaviour = behaviour;
            return this;
        }

        /** Excludes the block from collision entirely; the physics pass skips it. */
        public Builder noCollision() {
            this.collidable = false;
            return this;
        }

        /**
         * Sets the surface behaviour — friction, restitution and damping — exposed to the
         * solver.
         */
        public Builder physics(PhysicsMaterialType physicsMaterial) {
            if (physicsMaterial == null) {
                throw new IllegalArgumentException(
                        "Physics material must not be null for " + id);
            }
            this.physicsMaterial = physicsMaterial;
            return this;
        }

        /**
         * Declares explicit collision boxes in block-local space, each coordinate
         * in {@code [0,1]}. Mutually exclusive with {@link #collisionFromModel()}.
         */
        public Builder collisionShape(AABB... boxes) {
            if (boxes == null || boxes.length == 0) {
                throw new IllegalArgumentException(
                        "collisionShape needs at least one box for " + id
                        + "; use noCollision() for a block with no collision");
            }
            this.collisionBoxes = List.of(boxes);
            return this;
        }

        /**
         * Derives the collision boxes from the model's element geometry when models are
         * resolved, keeping shape and collision in step. Mutually exclusive with
         * {@link #collisionShape}.
         */
        public Builder collisionFromModel() {
            this.deriveCollisionFromModel = true;
            return this;
        }

        /**
         * Marks the block as never drawn, so no model or material is resolved. Air is the
         * canonical case.
         */
        public Builder modelless() {
            this.rendered = false;
            return this;
        }

        /**
         * Validates the combination and produces the block.
         *
         * @throws IllegalStateException if the requested options contradict each other.
         */
        public Block build() {
            if (deriveCollisionFromModel && collisionBoxes != null) {
                throw new IllegalStateException(
                        id + " declares both an explicit collisionShape "
                        + "and collisionFromModel; pick one");
            }
            if (deriveCollisionFromModel && !collidable) {
                throw new IllegalStateException(
                        id + " asks for collisionFromModel but is "
                        + "noCollision; there is nothing to derive");
            }
            if (deriveCollisionFromModel && !rendered) {
                throw new IllegalStateException(
                        id + " asks for collisionFromModel but is "
                        + "modelless; there is no model to derive from");
            }
            if (collisionBoxes != null && !collidable) {
                throw new IllegalStateException(
                        id + " declares a collisionShape but is "
                        + "noCollision; remove one");
            }
            if (fullBlock && !rendered) {
                throw new IllegalStateException(
                        id + " is modelless but marked fullBlock; a block "
                        + "that is never drawn cannot occlude its neighbours");
            }
            if (modelId != null && !rendered) {
                throw new IllegalStateException(
                        id + " is modelless but declares a model");
            }
            return new Block(this);
        }
    }
}
