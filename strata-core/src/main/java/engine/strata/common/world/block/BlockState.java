package engine.strata.common.world.block;

import engine.strata.api.state.Property;
import engine.strata.api.state.PropertyValues;
import engine.strata.common.world.block.model.BlockModel;
import engine.strata.common.world.block.model.BlockModelMaterial;

import java.util.List;

// ===============================================================
// BlockState
// ===============================================================

/**
 * One block type with one specific combination of its property values.
 *
 * <p>Every state a block can hold is enumerated at registration and shared: a
 * million oak stairs facing north all reference the same {@code BlockState}
 * object. The world stores a dense integer id per voxel, never a reference, so
 * properties add nothing to chunk memory.
 *
 * <p>States are immutable. {@link #with(Property, Comparable)} does not modify
 * anything &mdash; it resolves to the sibling state that already carries the
 * requested value, through a precomputed table, so changing a property is an array
 * read rather than a rebuild. Without that table, a door toggling {@code open}
 * would re-derive its whole value map on every interaction.
 */
public final class BlockState {

    private final Block block;
    private final PropertyValues values;
    private final int localIndex;

    /**
     * Global id across every registered block's states, assigned after
     * registration closes. This is the value chunk storage, save files, and the
     * network protocol carry.
     */
    private int globalId = -1;

    /**
     * Transition table: for property {@code p} at declaration index {@code i} and
     * its value at index {@code v}, {@code transitions[i][v]} is the sibling state
     * identical to this one but for that value. Populated once by
     * {@link #linkTransitions}, after all of a block's states exist.
     */
    private BlockState[][] transitions;

    /**
     * The geometry this state renders as, already rotated to its orientation.
     *
     * <p>Per state rather than per block: a stair facing east is the same authored
     * model as one facing north, turned 90 degrees, and the mesher must be handed
     * the turned one. Assigned during model resolution.
     */
    private BlockModel model;

    /** The per-face PBR material derived from {@link #model}. */
    private BlockMaterial material;

    BlockState(Block block, PropertyValues values, int localIndex) {
        this.block = block;
        this.values = values;
        this.localIndex = localIndex;
    }

    // ===============================================================
    // Identity
    // ===============================================================

    /** @return the block this is a state of. */
    public Block getBlock() {
        return block;
    }

    /** @return this state's index within its own block's state list. */
    public int getLocalIndex() {
        return localIndex;
    }

    /**
     * @return the global state id used by chunk storage, saves, and the protocol;
     *         {@code -1} until {@link BlockStates} has assigned ids.
     */
    public int getGlobalId() {
        return globalId;
    }

    /** Assigns the global id. Called only by {@link BlockStates}. */
    void assignGlobalId(int globalId) {
        if (this.globalId != -1) {
            throw new IllegalStateException(
                    "Global id already assigned for " + this);
        }
        this.globalId = globalId;
    }

    /**
     * Forgets the assigned id, so this state can be given one again.
     *
     * <p>Only for {@link BlockStates#resetForTesting()}. The id space is built once in
     * a running game, which is what {@link #assignGlobalId} refuses to let anything
     * undo &mdash; but the registry's states outlive any one test, so a table torn down
     * without also unassigning them leaves every later rebuild throwing.
     */
    void clearGlobalId() {
        this.globalId = -1;
    }

    /** @return {@code true} if this is its block's default state. */
    public boolean isDefault() {
        return localIndex == 0;
    }

    // ===============================================================
    // Appearance
    // ===============================================================

    /**
     * @return the model this state renders as, rotated to its orientation, or
     *         {@code null} before models are resolved.
     */
    public BlockModel getModel() {
        return model;
    }

    /**
     * @return the per-face material for this state, or {@code null} before models
     *         are resolved.
     */
    public BlockMaterial getMaterial() {
        return material;
    }

    /**
     * Assigns the resolved model and derives its material. Called once per state
     * during model resolution.
     *
     * @param model the resolved, already-rotated model.
     */
    public void assignModel(BlockModel model) {
        this.model = model;
        this.material = model == null ? null
                : BlockModelMaterial.fromModel(model);
    }

    // ===============================================================
    // Property Access
    // ===============================================================

    /**
     * Reads a property.
     *
     * @param property the property to read.
     * @return the value this state holds.
     * @throws IllegalArgumentException if this block never declared it.
     */
    public <T extends Comparable<T>> T get(Property<T> property) {
        return values.get(property);
    }

    /**
     * @param property a property to test.
     * @return {@code true} if this state carries it.
     */
    public boolean has(Property<?> property) {
        return values.has(property);
    }

    /** @return every property and value this state holds. */
    public PropertyValues getValues() {
        return values;
    }

    /**
     * Resolves the state identical to this one except for one property.
     *
     * @param property the property to change.
     * @param value    the value to change it to.
     * @return the sibling state, or {@code this} when it already holds that value.
     * @throws IllegalArgumentException if the property is not declared on this
     *                                  block, or the value is not legal for it.
     */
    public <T extends Comparable<T>> BlockState with(Property<T> property, T value) {
        int propertyIndex = block.getStateDefinition().properties().indexOf(property);
        if (propertyIndex < 0) {
            throw new IllegalArgumentException(
                    block.getId() + " has no property '"
                    + property.name() + "'");
        }
        int valueIndex = property.indexOf(value);
        if (valueIndex < 0) {
            throw new IllegalArgumentException(
                    "'" + value + "' is not a legal value of '"
                    + property.name() + "' on " + block.getId());
        }
        return transitions[propertyIndex][valueIndex];
    }

    /**
     * Resolves the next value of a property, wrapping at the end &mdash; the
     * rotate-on-interact and cycle-through-variants case.
     *
     * @param property the property to advance.
     * @return the sibling state holding the following value.
     */
    public <T extends Comparable<T>> BlockState cycle(Property<T> property) {
        List<T> legal = property.values();
        int next = (property.indexOf(get(property)) + 1) % legal.size();
        return with(property, legal.get(next));
    }

    // ===============================================================
    // Wiring
    // ===============================================================

    /**
     * Builds this state's transition table.
     *
     * <p>Separate from construction because a transition points at a sibling state,
     * and no sibling exists until the whole set has been enumerated. Called once
     * per state by {@link Block} immediately after enumeration.
     *
     * @param siblings every state of this block, indexed by local index.
     */
    void linkTransitions(List<BlockState> siblings) {
        List<Property<?>> properties = block.getStateDefinition().properties();
        transitions = new BlockState[properties.size()][];

        /*
         * Local indices are mixed-radix with the last declared property varying
         * fastest, so the stride of property i is the product of the value counts of
         * every property after it. Changing one property means stepping the index by
         * that stride times the value delta.
         */
        int stride = 1;
        for (int i = properties.size() - 1; i >= 0; i--) {
            Property<?> property = properties.get(i);
            int count = property.valueCount();
            int currentValueIndex = indexOfCurrentValue(property);

            BlockState[] row = new BlockState[count];
            for (int v = 0; v < count; v++) {
                row[v] = siblings.get(localIndex + (v - currentValueIndex) * stride);
            }
            transitions[i] = row;

            stride *= count;
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private int indexOfCurrentValue(Property<?> property) {
        return ((Property) property).indexOf(values.get((Property) property));
    }

    // ===============================================================
    // Presentation
    // ===============================================================

    /**
     * @return {@code strata:stone} for a property-less state, or
     *         {@code strata:stair[facing=north,half=bottom]} when properties exist.
     */
    @Override
    public String toString() {
        String rendered = values.toString();
        return rendered.isEmpty() ? block.getId().toString()
                : block.getId() + "[" + rendered + "]";
    }
}
