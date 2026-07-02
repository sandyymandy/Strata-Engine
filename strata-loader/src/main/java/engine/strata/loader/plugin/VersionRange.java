package engine.strata.loader.plugin;

import engine.strata.loader.StrataBootException;

import java.util.Objects;

/**
 * A simple semantic version range used to validate plugin dependency
 * constraints during DAG resolution.
 *
 * <p>Supported syntax:
 * <ul>
 *   <li>{@code "1.2.3"}   — exact match only.</li>
 *   <li>{@code ">=1.2.3"} — at least the given version.</li>
 *   <li>{@code ">1.2.3"}  — strictly greater than the given version.</li>
 *   <li>{@code "<=1.2.3"} — at most the given version.</li>
 *   <li>{@code "<1.2.3"}  — strictly less than the given version.</li>
 *   <li>{@code "*"}       — any version satisfies.</li>
 * </ul>
 *
 * <p>Versions are compared component-wise as dot-separated integers
 * (e.g. {@code 1.2.3} → {@code [1, 2, 3]}). Missing trailing components are
 * treated as {@code 0} (so {@code 1.2} is equivalent to {@code 1.2.0}).
 * Non-numeric suffixes (e.g. {@code -alpha}) are stripped before comparison.
 */
public final class VersionRange {

    private final String operator;
    private final int[]  components;
    private final boolean matchesAny;

    private VersionRange(String operator, int[] components, boolean matchesAny) {
        this.operator   = operator;
        this.components = components;
        this.matchesAny = matchesAny;
    }

    // ===============================================================
    // Parsing
    // ===============================================================

    /**
     * Parses a version range string such as {@code ">=1.2.3"} or {@code "1.0.0"}.
     *
     * @param raw the raw range string from {@code strata.plugin.json}.
     * @return a parsed {@link VersionRange}.
     * @throws StrataBootException if the syntax is not recognised.
     */
    public static VersionRange parse(String raw) {
        String trimmed = raw.trim();

        if (trimmed.equals("*")) {
            return new VersionRange("*", new int[0], true);
        }

        String operator;
        String versionPart;

        if (trimmed.startsWith(">=") || trimmed.startsWith("<=")) {
            operator    = trimmed.substring(0, 2);
            versionPart = trimmed.substring(2);
        } else if (trimmed.startsWith(">") || trimmed.startsWith("<")) {
            operator    = trimmed.substring(0, 1);
            versionPart = trimmed.substring(1);
        } else {
            operator    = "=";
            versionPart = trimmed;
        }

        return new VersionRange(operator, parseComponents(versionPart.trim()), false);
    }

    // ===============================================================
    // Satisfaction Check
    // ===============================================================

    /**
     * Returns whether {@code actualVersion} satisfies this range.
     *
     * @param actualVersion the version string actually present (e.g. {@code "1.3.0"}).
     * @return {@code true} if {@code actualVersion} satisfies this constraint.
     */
    public boolean isSatisfiedBy(String actualVersion) {
        if (matchesAny) return true;

        int[] actual = parseComponents(actualVersion);
        int   cmp    = compare(actual, components);

        return switch (operator) {
            case "="  -> cmp == 0;
            case ">=" -> cmp >= 0;
            case ">"  -> cmp > 0;
            case "<=" -> cmp <= 0;
            case "<"  -> cmp < 0;
            default   -> false;
        };
    }

    @Override
    public String toString() {
        return matchesAny ? "*" : operator + String.join(".",
            java.util.Arrays.stream(components).mapToObj(String::valueOf).toList());
    }

    // ===============================================================
    // Helpers
    // ===============================================================

    private static int[] parseComponents(String version) {
        // Strip any non-numeric pre-release/build suffix (e.g. "1.2.3-alpha" -> "1.2.3").
        String numericPart = version.split("[-+]")[0];
        String[] parts = numericPart.split("\\.");
        int[] result = new int[Math.max(parts.length, 3)];

        for (int i = 0; i < parts.length; i++) {
            try {
                result[i] = Integer.parseInt(parts[i].trim());
            } catch (NumberFormatException e) {
                throw new StrataBootException(
                    "[VersionRange] - Fatal - Could not parse version component '"
                    + parts[i] + "' in version string '" + version + "'.", e);
            }
        }
        return result;
    }

    private static int compare(int[] a, int[] b) {
        int len = Math.max(a.length, b.length);
        for (int i = 0; i < len; i++) {
            int av = i < a.length ? a[i] : 0;
            int bv = i < b.length ? b[i] : 0;
            if (av != bv) return Integer.compare(av, bv);
        }
        return 0;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof VersionRange that)) return false;
        return matchesAny == that.matchesAny
            && Objects.equals(operator, that.operator)
            && java.util.Arrays.equals(components, that.components);
    }

    @Override
    public int hashCode() {
        return Objects.hash(operator, java.util.Arrays.hashCode(components), matchesAny);
    }
}
