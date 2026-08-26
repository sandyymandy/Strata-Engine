package engine.strata.api.state;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// ===============================================================
// StateDefinition
// ===============================================================

/**
 * The complete set of states one owner &mdash; a block &mdash; can hold.
 *
 * <p>Every combination of the owner's properties is enumerated once here, at
 * registration, into a flat list addressed by a dense local index. That is what
 * makes properties free at runtime: the world stores one integer per voxel, and
 * reading {@code facing} is an array read rather than a map lookup.
 *
 * <p>The enumeration is deterministic &mdash; properties keep declaration order
 * and each property keeps its {@link Property#values()} order &mdash; so the same
 * declarations always produce the same local indices. Save files and the network
 * protocol depend on that, though they address states through a
 * {@code RegistrySnapshot} rather than raw indices so a changed declaration is
 * detected rather than silently misread.
 *
 * @param <O> the owner type, e.g. a block.
 * @param <S> the state type produced for that owner.
 */
public final class StateDefinition<O, S> {

    /**
     * Builds one state from its resolved property values. The state type is owned
     * by the caller, so this class stays free of any block dependency.
     *
     * @param <O> the owner type.
     * @param <S> the state type.
     */
    public interface StateFactory<O, S> {
        S create(O owner, PropertyValues values, int localIndex);
    }

    private final O owner;
    private final List<Property<?>> properties;
    private final List<S> states;
    private final S defaultState;

    private StateDefinition(O owner, List<Property<?>> properties, List<S> states, S defaultState) {
        this.owner = owner;
        this.properties = properties;
        this.states = states;
        this.defaultState = defaultState;
    }

    /**
     * Enumerates every state for an owner.
     *
     * <p>With no properties the result is a single state, so a plain block and a
     * stair are handled by exactly the same code path &mdash; there is no
     * "stateless block" special case anywhere downstream.
     *
     * @param owner      the owning block.
     * @param properties the owner's properties, in declaration order.
     * @param factory    builds each state.
     * @return the populated definition.
     */
    public static <O, S> StateDefinition<O, S> enumerate(
            O owner, List<Property<?>> properties, StateFactory<O, S> factory) {

        List<Property<?>> declared = List.copyOf(properties);
        int total = 1;
        for (Property<?> property : declared) {
            total *= property.valueCount();
        }

        List<S> built = new ArrayList<>(total);
        for (int index = 0; index < total; index++) {
            built.add(factory.create(owner, valuesAt(declared, index), index));
        }

        return new StateDefinition<>(owner, declared, Collections.unmodifiableList(built),
                built.get(0));
    }

    /**
     * Decodes a local index into one value per property.
     *
     * <p>Mixed-radix, least-significant property first: the last declared property
     * varies fastest. Index {@code 0} therefore selects every property's first
     * value, which is what makes the default state predictable from the
     * declarations alone.
     */
    private static PropertyValues valuesAt(List<Property<?>> properties, int index) {
        /*
         * The radix decode runs last property first, but the resulting map must be
         * in declaration order: it is what PropertyValues.toString renders, and a
         * reversed listing there would misrepresent the state in logs, error
         * messages, and anything that parses that form back.
         */
        Comparable<?>[] decoded = new Comparable<?>[properties.size()];
        int remaining = index;
        for (int i = properties.size() - 1; i >= 0; i--) {
            Property<?> property = properties.get(i);
            int count = property.valueCount();
            decoded[i] = property.values().get(remaining % count);
            remaining /= count;
        }

        Map<Property<?>, Comparable<?>> resolved = new LinkedHashMap<>();
        for (int i = 0; i < properties.size(); i++) {
            resolved.put(properties.get(i), decoded[i]);
        }
        return new PropertyValues(resolved);
    }

    /** @return the owning block. */
    public O owner() {
        return owner;
    }

    /** @return the properties, in declaration order. */
    public List<Property<?>> properties() {
        return properties;
    }

    /** @return every state, indexed by local index. */
    public List<S> states() {
        return states;
    }

    /** @return the number of states this owner has; at least one. */
    public int size() {
        return states.size();
    }

    /**
     * @return the state at local index {@code 0} &mdash; every property's first
     *         declared value.
     */
    public S defaultState() {
        return defaultState;
    }

    /**
     * @param localIndex an index into {@link #states()}.
     * @return the state at that index.
     * @throws IndexOutOfBoundsException if the index is not a valid state.
     */
    public S byIndex(int localIndex) {
        return states.get(localIndex);
    }
}
