package engine.strata.api.state;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

// ===============================================================
// EnumProperty
// ===============================================================

/**
 * A property over an enum, optionally restricted to a subset of its constants.
 *
 * <p>The subset form is what lets one enum serve several properties: a single
 * {@code Direction} enum backs a full six-way {@code facing} as well as the
 * four-way horizontal facing a stair or chest wants, without a second enum or a
 * runtime check that the vertical values never occur.
 *
 * @param <E> the enum type.
 */
public final class EnumProperty<E extends Enum<E> & Comparable<E>> extends Property<E> {

    private final List<E> values;
    private final Map<String, E> byName;
    private final Map<E, String> names;

    private EnumProperty(String name, Class<E> type, List<E> values) {
        super(name, type);
        if (values.isEmpty()) {
            throw new IllegalArgumentException(
                    "Enum property '" + name + "' needs at least one value");
        }
        this.values = List.copyOf(values);

        /*
         * Names are cached both ways at construction. parse() sits on the model and
         * save-file load paths, where a linear scan of the constants per lookup
         * would show up.
         */
        this.byName = new HashMap<>(values.size() * 2);
        this.names = new EnumMap<>(type);
        for (E value : this.values) {
            String serialised = value.name().toLowerCase();
            if (byName.put(serialised, value) != null) {
                throw new IllegalArgumentException(
                        "Enum property '" + name
                        + "' has two values serialising to '" + serialised + "'");
            }
            names.put(value, serialised);
        }
    }

    /**
     * Creates a property over every constant of the enum.
     *
     * @param name the property name.
     * @param type the enum class.
     * @return a new enum property.
     */
    public static <E extends Enum<E> & Comparable<E>> EnumProperty<E> of(String name, Class<E> type) {
        return new EnumProperty<>(name, type, Arrays.asList(type.getEnumConstants()));
    }

    /**
     * Creates a property over a chosen subset of the enum's constants, in the order
     * the enum declares them.
     *
     * @param name    the property name.
     * @param type    the enum class.
     * @param allowed the permitted constants.
     * @return a new enum property.
     */
    @SafeVarargs
    public static <E extends Enum<E> & Comparable<E>> EnumProperty<E> of(
            String name, Class<E> type, E... allowed) {

        /*
         * Ordered by ordinal rather than by argument order, so two properties over
         * the same subset produce identical state ordering however they were
         * written at the declaration site.
         */
        List<E> ordered = new ArrayList<>(Arrays.asList(allowed));
        ordered.sort(Enum::compareTo);
        return new EnumProperty<>(name, type, ordered);
    }

    @Override
    public List<E> values() {
        return values;
    }

    @Override
    public Optional<E> parse(String serialised) {
        return Optional.ofNullable(byName.get(serialised));
    }

    @Override
    public String nameOf(E value) {
        String serialised = names.get(value);
        if (serialised == null) {
            throw new IllegalArgumentException(
                    value + " is not a legal value of '" + name() + "'");
        }
        return serialised;
    }
}
