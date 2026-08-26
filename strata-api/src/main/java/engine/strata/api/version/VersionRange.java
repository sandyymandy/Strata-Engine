package engine.strata.api.version;

import java.util.Objects;

// ===============================================================
// VersionRange
// ===============================================================

/**
 * A constraint on a {@link Version}, such as {@code ">=1.2.3"} or {@code "*"}.
 *
 * <p>What an addon declares about the API it was built against, and what the loader
 * checks a dependency against. Deliberately small: comparison operators and a
 * wildcard, no unions or exclusions. A dependency system rich enough to express
 * every conceivable constraint is one nobody can predict the behaviour of, and the
 * cases beyond these are better solved by releasing a compatible version than by
 * writing a cleverer range.
 *
 * <table>
 *   <caption>Syntax</caption>
 *   <tr><td>{@code *}</td><td>any version</td></tr>
 *   <tr><td>{@code 1.2.3}</td><td>exactly that version</td></tr>
 *   <tr><td>{@code >=1.2.3}</td><td>at least it</td></tr>
 *   <tr><td>{@code >1.2.3}</td><td>strictly newer</td></tr>
 *   <tr><td>{@code <=1.2.3}</td><td>at most it</td></tr>
 *   <tr><td>{@code <1.2.3}</td><td>strictly older</td></tr>
 *   <tr><td>{@code ^1.2.3}</td><td>at least it, same major</td></tr>
 * </table>
 *
 * <p>The caret form is the one worth reaching for. Under an additive-only policy
 * within a major version, {@code ^1.2.3} says exactly what an addon means: it needs
 * the features of 1.2.3 and will keep working until the next breaking release.
 *
 * <p>Immutable and safe to share.
 */
public final class VersionRange {

    /** Matches every version. */
    public static final VersionRange ANY = new VersionRange(Operator.ANY, null);

    private enum Operator {
        ANY("*"),
        EXACTLY("="),
        AT_LEAST(">="),
        NEWER_THAN(">"),
        AT_MOST("<="),
        OLDER_THAN("<"),
        SAME_MAJOR("^");

        private final String symbol;

        Operator(String symbol) {
            this.symbol = symbol;
        }
    }

    private final Operator operator;
    private final Version bound;

    private VersionRange(Operator operator, Version bound) {
        this.operator = operator;
        this.bound = bound;
    }

    // ===============================================================
    // Construction
    // ===============================================================

    /**
     * Parses a range.
     *
     * @param raw the range string.
     * @return the parsed range.
     * @throws IllegalArgumentException if the syntax or the version is not valid.
     */
    public static VersionRange parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException(
                    "A version range must not be empty");
        }

        String trimmed = raw.trim();
        if (trimmed.equals("*")) {
            return ANY;
        }

        for (Operator candidate : new Operator[]{
                Operator.AT_LEAST, Operator.AT_MOST, Operator.NEWER_THAN,
                Operator.OLDER_THAN, Operator.SAME_MAJOR}) {
            if (trimmed.startsWith(candidate.symbol)) {
                return new VersionRange(candidate,
                        Version.parse(trimmed.substring(candidate.symbol.length())));
            }
        }

        String bare = trimmed.startsWith("=") ? trimmed.substring(1) : trimmed;
        return new VersionRange(Operator.EXACTLY, Version.parse(bare));
    }

    /**
     * @param minimum the lowest acceptable version.
     * @return a range accepting that version and anything newer.
     */
    public static VersionRange atLeast(Version minimum) {
        return new VersionRange(Operator.AT_LEAST, minimum);
    }

    /**
     * @param version the required version.
     * @return a range accepting that version and any newer one sharing its major.
     */
    public static VersionRange sameMajor(Version version) {
        return new VersionRange(Operator.SAME_MAJOR, version);
    }

    // ===============================================================
    // Satisfaction
    // ===============================================================

    /**
     * @param version a version to test.
     * @return {@code true} if it satisfies this range.
     */
    public boolean contains(Version version) {
        if (operator == Operator.ANY) {
            return true;
        }
        int comparison = version.compareTo(bound);
        return switch (operator) {
            case EXACTLY -> comparison == 0;
            case AT_LEAST -> comparison >= 0;
            case NEWER_THAN -> comparison > 0;
            case AT_MOST -> comparison <= 0;
            case OLDER_THAN -> comparison < 0;
            case SAME_MAJOR -> comparison >= 0 && version.sameMajorAs(bound);
            case ANY -> true;
        };
    }

    /**
     * @param version a version string to test.
     * @return {@code true} if it satisfies this range.
     * @throws IllegalArgumentException if the string is not a version.
     */
    public boolean contains(String version) {
        return contains(Version.parse(version));
    }

    /** @return the version this range is expressed against, or {@code null} for {@link #ANY}. */
    public Version bound() {
        return bound;
    }

    @Override
    public String toString() {
        return operator == Operator.ANY ? "*" : operator.symbol + bound;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof VersionRange other
                && operator == other.operator
                && Objects.equals(bound, other.bound);
    }

    @Override
    public int hashCode() {
        return Objects.hash(operator, bound);
    }
}
