package engine.strata.loader.plugin;

import engine.strata.api.registry.Identifier;
import engine.strata.api.version.VersionRange;
import engine.strata.loader.StrataBootException;

/**
 * One formal relationship a plugin declares with another: which plugin, which of its
 * versions the declaration is about, and what the declaring plugin means by it.
 *
 * <pre>{@code
 * "depends":  { "strata:core": ">=0.1.0-alpha" }
 * "breaks":   { "oldaddon:main": "<2.0.0" }
 * }</pre>
 *
 * <p>The {@link DependencyKind} is what separates "this must be here" from "this must not
 * be", and the range means the same thing in both: the versions the statement covers.
 *
 * <p>The comparison rules are the API's {@link VersionRange}, because an addon declares the
 * same kind of constraint against the API version that the loader checks between plugins,
 * and two implementations of "is this version acceptable" would eventually disagree about
 * an edge case nobody would notice until a plugin mysteriously failed to load.
 *
 * <p>What belongs to the loader is the diagnostics, and that is what this type adds: a
 * malformed range or a malformed installed version fails the boot with a
 * {@link StrataBootException} naming the file to go and look at, rather than surfacing as
 * an argument exception from somewhere in the version code.
 */
public record DependencyConstraint(Identifier id, VersionRange versionRange,
                                   DependencyKind kind) {

    // ===============================================================
    // Parsing
    // ===============================================================

    /**
     * Parses one entry of a dependency block, with {@code source} naming the descriptor it
     * came from for the failure message.
     *
     * @param rawId    the other plugin's id.
     * @param rawRange the versions this statement is about.
     * @param source   the descriptor, for the failure message.
     * @param kind     which block it was declared under.
     * @throws StrataBootException if the id or the range cannot be parsed.
     */
    public static DependencyConstraint parse(String rawId, String rawRange, String source,
                                             DependencyKind kind) {
        Identifier id;
        try {
            id = Identifier.of(rawId);
        } catch (RuntimeException notAnIdentifier) {
            throw new StrataBootException(
                "Dependency id '" + rawId + "' in '" + source
                + "' is not a valid Identifier. Must be 'namespace:path'.", notAnIdentifier);
        }

        VersionRange range;
        try {
            range = VersionRange.parse(rawRange);
        } catch (IllegalArgumentException notARange) {
            throw new StrataBootException(
                "Version range '" + rawRange
                + "' for dependency '" + rawId + "' in '" + source + "' could not be parsed.",
                notARange);
        }

        return new DependencyConstraint(id, range, kind);
    }

    // ===============================================================
    // Checking
    // ===============================================================

    /**
     * Whether the version a plugin actually declares satisfies this constraint.
     *
     * <p>A version that will not parse fails the boot rather than reaching the caller as an
     * argument exception: it means some descriptor declares a version that is not one, and
     * naming it here is what turns that into something findable.
     *
     * @throws StrataBootException if {@code installedVersion} is not a version.
     */
    public boolean accepts(String installedVersion) {
        try {
            return versionRange.contains(installedVersion);
        } catch (IllegalArgumentException notAVersion) {
            throw new StrataBootException(
                "'" + id + "' declares version '" + installedVersion
                + "', which is not a version, so it cannot be checked against "
                + versionRange + ".", notAVersion);
        }
    }

    @Override
    public String toString() {
        return kind.key() + " " + id + " " + versionRange;
    }
}
