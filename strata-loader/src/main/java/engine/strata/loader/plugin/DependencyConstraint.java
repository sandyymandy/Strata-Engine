package engine.strata.loader.plugin;

import engine.strata.api.registry.Identifier;
import engine.strata.loader.StrataBootException;

/**
 * A single formal dependency declaration parsed from a plugin's
 * {@code "depends"} block in {@code strata.plugin.json}.
 *
 * <p>Replaces the previous raw-string dependency representation. Each
 * constraint pairs the required plugin's {@link Identifier} with a
 * {@link VersionRange} describing which versions of that plugin are
 * acceptable, enabling formal version validation during DAG resolution
 * in {@link PluginGraph}.
 *
 * <p>Example JSON this is parsed from:
 * <pre>{@code
 * "depends": { "strata:core": ">=0.1.0" }
 * }</pre>
 *
 * @param id           the {@link Identifier} of the required plugin.
 * @param versionRange the parsed {@link VersionRange} the dependency must satisfy.
 */
public record DependencyConstraint(Identifier id, VersionRange versionRange) {

    // ===============================================================
    // Parsing
    // ===============================================================

    /**
     * Parses a single dependency entry from {@code "depends"}.
     *
     * @param rawId    the raw key string (expected to be a valid {@code namespace:path} id).
     * @param rawRange the raw version range string (e.g. {@code ">=0.1.0"}).
     * @param source   a human-readable source name for error messages.
     * @return a parsed {@link DependencyConstraint}.
     * @throws StrataBootException if the id or range cannot be parsed.
     */
    public static DependencyConstraint parse(String rawId, String rawRange, String source) {
        Identifier id;
        try {
            id = Identifier.of(rawId);
        } catch (Exception e) {
            throw new StrataBootException(
                "[DependencyConstraint] - Fatal - Dependency id '" + rawId + "' in '" + source
                + "' is not a valid Identifier. Must be 'namespace:path'.", e);
        }

        VersionRange range;
        try {
            range = VersionRange.parse(rawRange);
        } catch (Exception e) {
            throw new StrataBootException(
                "[DependencyConstraint] - Fatal - Version range '" + rawRange
                + "' for dependency '" + rawId + "' in '" + source + "' could not be parsed.", e);
        }

        return new DependencyConstraint(id, range);
    }

    @Override
    public String toString() {
        return id + " " + versionRange;
    }
}
