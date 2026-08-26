package engine.strata.loader.plugin;

import engine.strata.api.registry.Identifier;
import engine.strata.loader.StrataBootException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plugin dependency constraints, and the loader's half of the contract.
 *
 * <p>The comparison rules belong to the API's {@code VersionRange} and are covered by
 * {@code VersionSystemTest}. What is checked here is what this type adds: that a bad
 * descriptor fails the <em>boot</em>, with a message naming the file, rather than escaping
 * as an argument exception from inside the version code.
 *
 * <p>Plugin resolution decides whether the engine starts at all, so a regression here
 * presents as a mysterious startup failure rather than a failing test.
 */
final class DependencyConstraintTest {

    private static final String SOURCE = "myaddon/strata.plugin.json";

    @Test
    void aConstraintCarriesTheIdRangeAndKindItWasDeclaredWith() {
        DependencyConstraint dep = DependencyConstraint.parse(
                "strata:core", ">=1.2.3", SOURCE, DependencyKind.DEPENDS);

        assertEquals(Identifier.of("strata:core"), dep.id());
        assertEquals(">=1.2.3", dep.versionRange().toString());
        assertEquals(DependencyKind.DEPENDS, dep.kind());
        assertEquals("depends strata:core >=1.2.3", dep.toString(),
                "the kind belongs in the text form: 'breaks strata:core >=1.2.3' means the"
                        + " opposite of the same line without it");
    }

    @Test
    void aConstraintAcceptsExactlyWhatItsRangeDoes() {
        DependencyConstraint dep = DependencyConstraint.parse(
                "strata:core", ">=1.2.3", SOURCE, DependencyKind.DEPENDS);

        assertTrue(dep.accepts("1.2.3"));
        assertTrue(dep.accepts("2.0.0"));
        assertFalse(dep.accepts("1.2.2"));
    }

    @Test
    void aPreReleaseDoesNotSatisfyAFloorAtItsOwnRelease() {
        /*
         * The trap an addon author hits first. A pre-release is on the way to its release,
         * not at it, so an addon targeting a pre-release engine has to say so.
         */
        DependencyConstraint atRelease =
                DependencyConstraint.parse(
                        "strata:core", ">=0.1.0", SOURCE, DependencyKind.DEPENDS);
        DependencyConstraint atPreRelease =
                DependencyConstraint.parse(
                        "strata:core", ">=0.1.0-alpha", SOURCE, DependencyKind.DEPENDS);

        assertFalse(atRelease.accepts("0.1.0-alpha"));
        assertTrue(atPreRelease.accepts("0.1.0-alpha"));
        assertTrue(DependencyConstraint.parse(
                "strata:core", "*", SOURCE, DependencyKind.DEPENDS).accepts("0.1.0-alpha"));
    }

    // ===============================================================
    // A bad descriptor fails the boot, and says which one
    // ===============================================================

    @Test
    void aMalformedIdFailsTheBootNamingTheDescriptor() {
        StrataBootException failure = assertThrows(StrataBootException.class,
                () -> DependencyConstraint.parse(
                        "not an id", ">=1.0.0", SOURCE, DependencyKind.DEPENDS));

        assertTrue(failure.getMessage().contains(SOURCE), failure.getMessage());
    }

    @Test
    void aMalformedRangeFailsTheBootNamingTheDependency() {
        StrataBootException failure = assertThrows(StrataBootException.class,
                () -> DependencyConstraint.parse(
                        "strata:core", ">=one.two", SOURCE, DependencyKind.DEPENDS));

        assertTrue(failure.getMessage().contains("strata:core"), failure.getMessage());
        assertTrue(failure.getMessage().contains(SOURCE), failure.getMessage());

        assertThrows(StrataBootException.class,
                () -> DependencyConstraint.parse(
                        "strata:core", "", SOURCE, DependencyKind.DEPENDS));
    }

    @Test
    void aMalformedInstalledVersionFailsTheBootToo() {
        /*
         * The other end of the same problem: the range parsed, but the plugin being checked
         * declares a version that is not one. Left unwrapped this surfaced as an
         * IllegalArgumentException from the version code, with nothing naming the plugin.
         */
        DependencyConstraint dep = DependencyConstraint.parse(
                "strata:core", ">=1.0.0", SOURCE, DependencyKind.DEPENDS);

        StrataBootException failure =
                assertThrows(StrataBootException.class, () -> dep.accepts("not-a-version"));

        assertTrue(failure.getMessage().contains("strata:core"), failure.getMessage());
        assertTrue(failure.getMessage().contains("not-a-version"), failure.getMessage());
    }
}
