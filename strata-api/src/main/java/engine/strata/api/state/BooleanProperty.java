package engine.strata.api.state;

import java.util.List;
import java.util.Optional;

// ===============================================================
// BooleanProperty
// ===============================================================

/**
 * A two-valued property: {@code open}, {@code powered}, {@code lit}, {@code waterlogged}.
 *
 * <p>Doubles its block's state count, so a block with four independent booleans
 * already has sixteen states. That is fine &mdash; states are enumerated once at
 * registration and cost a dense id, not memory per placement &mdash; but it is
 * worth keeping in mind when a fifth flag looks tempting.
 */
public final class BooleanProperty extends Property<Boolean> {

    /**
     * {@code false} before {@code true}, so the {@code false} variant takes the
     * lower state id and a block's default state is the "off" one when no explicit
     * default is set.
     */
    private static final List<Boolean> VALUES = List.of(Boolean.FALSE, Boolean.TRUE);

    private BooleanProperty(String name) {
        super(name, Boolean.class);
    }

    /**
     * @param name the property name.
     * @return a new boolean property.
     */
    public static BooleanProperty of(String name) {
        return new BooleanProperty(name);
    }

    @Override
    public List<Boolean> values() {
        return VALUES;
    }

    @Override
    public Optional<Boolean> parse(String serialised) {
        if ("true".equals(serialised))  return Optional.of(Boolean.TRUE);
        if ("false".equals(serialised)) return Optional.of(Boolean.FALSE);
        return Optional.empty();
    }

    @Override
    public String nameOf(Boolean value) {
        return value.toString();
    }
}
