package engine.strata.api.state;

import java.util.List;
import java.util.Optional;

// ===============================================================
// IntProperty
// ===============================================================

/**
 * A property over a contiguous integer range: a growth stage, a redstone signal
 * level, a layer count.
 *
 * <p>The range is inclusive at both ends and contributes {@code max - min + 1}
 * states. Wide ranges multiply out quickly, so a value that is genuinely
 * unbounded &mdash; a furnace's burn timer, a counter &mdash; belongs in a data
 * channel rather than here.
 */
public final class IntProperty extends Property<Integer> {

    /**
     * Guards against a range that would explode the state table. A single property
     * contributing more than this is almost always a value that should be data
     * rather than state.
     */
    private static final int MAX_RANGE = 256;

    private final int min;
    private final int max;
    private final List<Integer> values;

    private IntProperty(String name, int min, int max) {
        super(name, Integer.class);
        if (min > max) {
            throw new IllegalArgumentException(
                    "Range for '" + name + "' is inverted: " + min + " > " + max);
        }
        int range = max - min + 1;
        if (range > MAX_RANGE) {
            throw new IllegalArgumentException(
                    "Range for '" + name + "' spans " + range
                    + " values, above the " + MAX_RANGE + " limit; a value this wide "
                    + "belongs in a block data channel, not the state table");
        }
        this.min = min;
        this.max = max;

        Integer[] boxed = new Integer[range];
        for (int i = 0; i < range; i++) {
            boxed[i] = min + i;
        }
        this.values = List.of(boxed);
    }

    /**
     * @param name the property name.
     * @param min  the lowest legal value, inclusive.
     * @param max  the highest legal value, inclusive.
     * @return a new integer property.
     */
    public static IntProperty of(String name, int min, int max) {
        return new IntProperty(name, min, max);
    }

    /** @return the lowest legal value. */
    public int min() {
        return min;
    }

    /** @return the highest legal value. */
    public int max() {
        return max;
    }

    @Override
    public List<Integer> values() {
        return values;
    }

    @Override
    public Optional<Integer> parse(String serialised) {
        try {
            int parsed = Integer.parseInt(serialised);
            return accepts(parsed) ? Optional.of(parsed) : Optional.empty();
        } catch (NumberFormatException notAnInt) {
            return Optional.empty();
        }
    }

    @Override
    public String nameOf(Integer value) {
        return value.toString();
    }
}
