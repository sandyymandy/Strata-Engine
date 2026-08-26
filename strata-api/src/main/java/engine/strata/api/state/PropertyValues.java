package engine.strata.api.state;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.StringJoiner;

// ===============================================================
// PropertyValues
// ===============================================================

/**
 * One resolved value per property &mdash; the contents of a single state.
 *
 * <p>Immutable. A state never mutates its values; asking for a different value
 * resolves to a <em>different, already-enumerated</em> state, which is what lets
 * states be shared freely across every voxel holding them.
 */
public final class PropertyValues {

    private final Map<Property<?>, Comparable<?>> values;

    PropertyValues(Map<Property<?>, Comparable<?>> values) {
        this.values = Collections.unmodifiableMap(new LinkedHashMap<>(values));
    }

    /**
     * Reads one property's value.
     *
     * @param property the property to read.
     * @return the value held for that property.
     * @throws IllegalArgumentException if the owning block never declared it.
     *         A silent {@code null} here would surface much later as a
     *         hard-to-place failure in whatever consumed the value.
     */
    @SuppressWarnings("unchecked")
    public <T extends Comparable<T>> T get(Property<T> property) {
        Comparable<?> value = values.get(property);
        if (value == null) {
            throw new IllegalArgumentException(
                    "Property '" + property.name()
                    + "' is not declared on this state (declared: " + names() + ")");
        }
        return (T) value;
    }

    /**
     * @param property a property to test.
     * @return {@code true} if this state carries it.
     */
    public boolean has(Property<?> property) {
        return values.containsKey(property);
    }

    /** @return every property and value, in declaration order. */
    public Map<Property<?>, Comparable<?>> asMap() {
        return values;
    }

    private String names() {
        StringJoiner joiner = new StringJoiner(", ");
        for (Property<?> property : values.keySet()) {
            joiner.add(property.name());
        }
        return joiner.length() == 0 ? "none" : joiner.toString();
    }

    /**
     * @return the values in {@code name=value} form, e.g.
     *         {@code facing=north,half=bottom}; empty for a property-less state.
     */
    @Override
    public String toString() {
        StringJoiner joiner = new StringJoiner(",");
        for (Map.Entry<Property<?>, Comparable<?>> entry : values.entrySet()) {
            joiner.add(entry.getKey().name() + "=" + serialise(entry.getKey(), entry.getValue()));
        }
        return joiner.toString();
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static String serialise(Property<?> property, Comparable<?> value) {
        return ((Property) property).nameOf(value);
    }
}
