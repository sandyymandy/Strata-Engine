package engine.strata.loader.plugin;

/**
 * What a plugin means by naming another one, which is five different things.
 *
 * <p>Only {@code depends} was expressible before, so everything else had to be squeezed
 * into it or left unsaid. The one that pays for itself immediately is {@link #BREAKS}:
 * without it two addons known to be incompatible load happily and fail later somewhere
 * unrelated, and whoever sees that failure has no way back to the pair that caused it.
 *
 * <p>The two axes are whether the other plugin should be there at all, and whether an
 * unmet expectation is fatal. Load order follows only from the kinds that mean "that one
 * first" — ordering against a plugin that must <em>not</em> be present is meaningless.
 */
public enum DependencyKind {

    /** Must be present and in range. Missing or unsatisfied fails the boot. */
    DEPENDS("depends", true, true, true),

    /** Should be present. Missing or unsatisfied is a warning, and nothing more. */
    RECOMMENDS("recommends", true, false, true),

    /** Might be of interest. Noted at debug and never acted on. */
    SUGGESTS("suggests", true, false, false),

    /** Known to interact badly. Present and in range is a warning. */
    CONFLICTS("conflicts", false, false, false),

    /** Known to be incompatible. Present and in range fails the boot. */
    BREAKS("breaks", false, true, false);

    private final String  key;
    private final boolean wanted;
    private final boolean fatal;
    private final boolean ordering;

    DependencyKind(String key, boolean wanted, boolean fatal, boolean ordering) {
        this.key      = key;
        this.wanted   = wanted;
        this.fatal    = fatal;
        this.ordering = ordering;
    }

    /** @return the block this kind is declared under in {@code strata.plugin.json}. */
    public String key() {
        return key;
    }

    /** @return {@code true} if the other plugin is meant to be there. */
    public boolean wanted() {
        return wanted;
    }

    /** @return {@code true} if an unmet expectation of this kind halts the boot. */
    public boolean fatal() {
        return fatal;
    }

    /** @return {@code true} if this kind means "load that one first". */
    public boolean ordering() {
        return ordering;
    }
}
