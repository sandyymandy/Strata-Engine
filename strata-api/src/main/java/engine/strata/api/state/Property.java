package engine.strata.api.state;

import java.util.List;
import java.util.Optional;

// ===============================================================
// Property
// ===============================================================

/**
 * A named, finite-valued attribute of a block &mdash; {@code facing}, {@code half},
 * {@code open}, {@code powered}, a growth stage.
 *
 * <p>Properties are the cheap half of per-block information. Because the value set
 * is finite and known at registration, every combination a block can hold is
 * enumerated once into a state table and addressed by a dense integer, so a
 * property costs <em>nothing</em> per placed block beyond the state id the chunk
 * already stores. Anything whose value set is unbounded &mdash; inventory
 * contents, sign text &mdash; is not a property and belongs in a data channel
 * instead.
 *
 * <p>A property is identity-compared, not value-compared: two separately
 * constructed properties with the same name and values are distinct, so a block
 * always refers to the exact constant it was declared with. Declare them once as
 * shared constants.
 *
 * @param <T> the value type; must be {@link Comparable} so states have a stable,
 *            reproducible ordering independent of hash iteration order.
 */
public abstract class Property<T extends Comparable<T>> {

    private final String name;
    private final Class<T> valueType;

    /**
     * @param name      the property name as it appears in model and state data;
     *                  lowercase, {@code [a-z0-9_]}.
     * @param valueType the runtime value class.
     */
    protected Property(String name, Class<T> valueType) {
        if (name == null || name.isEmpty()) {
            throw new IllegalArgumentException("Property name is required");
        }
        if (!name.matches("[a-z0-9_]+")) {
            throw new IllegalArgumentException(
                    "Property name '" + name
                    + "' must be lowercase alphanumeric or underscore");
        }
        this.name = name;
        this.valueType = valueType;
    }

    /** @return the property name. */
    public final String name() {
        return name;
    }

    /** @return the runtime class of this property's values. */
    public final Class<T> valueType() {
        return valueType;
    }

    /**
     * @return every legal value, in a stable order. The order is load-bearing: it
     *         determines the state ids written to disk and sent over the wire.
     */
    public abstract List<T> values();

    /**
     * Parses a value from its serialised name.
     *
     * @param serialised the value's name, as produced by {@link #nameOf}.
     * @return the value, or empty if the string names no legal value.
     */
    public abstract Optional<T> parse(String serialised);

    /**
     * @param value a legal value of this property.
     * @return the value's serialised name.
     */
    public abstract String nameOf(T value);

    /**
     * @return the number of legal values; the multiplier this property contributes
     *         to its block's state count.
     */
    public final int valueCount() {
        return values().size();
    }

    /**
     * @param value a value to locate.
     * @return the index of {@code value} within {@link #values()}, or {@code -1}.
     */
    public final int indexOf(T value) {
        return values().indexOf(value);
    }

    /**
     * @param value a candidate value.
     * @return {@code true} if this property accepts it.
     */
    public final boolean accepts(T value) {
        return value != null && values().contains(value);
    }

    @Override
    public final String toString() {
        return name + valueType.getSimpleName();
    }
}
