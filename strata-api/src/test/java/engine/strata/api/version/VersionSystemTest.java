package engine.strata.api.version;

import engine.strata.api.data.DataContainer;
import engine.strata.api.data.DataMigrations;
import engine.strata.api.registry.Identifier;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// VersionSystemTest
// ===============================================================

/**
 * Covers version comparison, format compatibility verdicts, the manifest that lets a
 * save be judged before it is opened, and the migration chain.
 *
 * <p>The four distinct failure verdicts carry the weight. A build that can only say
 * "cannot read this" produces error messages that tell a player nothing; the whole
 * point of separating too-new from too-old from unknown is that each has a different
 * remedy.
 */
final class VersionSystemTest {

    /** Formats declared per test class, since registration is permanent per identifier. */
    private static final FormatVersion SIMPLE = FormatVersion.register(
            Identifier.of("test:simple"), "simple", 1, 1);

    private static final FormatVersion EVOLVED = FormatVersion.register(
            Identifier.of("test:evolved"), "evolved", 3, 1);

    // ===============================================================
    // Version
    // ===============================================================

    @Test
    void versionsCompareComponentWise() {
        assertTrue(Version.parse("1.2.3").isNewerThan(Version.parse("1.2.2")));
        assertTrue(Version.parse("2.0.0").isNewerThan(Version.parse("1.99.99")));
        assertTrue(Version.parse("1.0.1").isNewerThan(Version.parse("1.0.0")));
        assertFalse(Version.parse("1.0.0").isNewerThan(Version.parse("1.0.0")));
    }

    @Test
    void missingTrailingComponentsAreZero() {
        assertEquals(Version.parse("1.2"), Version.parse("1.2.0"));
        assertEquals(Version.parse("1"), Version.parse("1.0.0"));
        assertEquals(Version.parse("1.2").hashCode(), Version.parse("1.2.0").hashCode(),
                "equal versions must hash alike or a map keyed on them breaks");
    }

    @Test
    void aPreReleaseSortsBeforeItsRelease() {
        /* 1.0.0-alpha is on the way to 1.0.0, not past it. */
        assertTrue(Version.parse("1.0.0-alpha").isOlderThan(Version.parse("1.0.0")));
        assertTrue(Version.parse("0.1.0-alpha").isOlderThan(Version.parse("0.1.0")));
        assertTrue(Version.parse("1.0.0-alpha").isPreRelease());
    }

    @Test
    void preReleasesOrderByStageThenNumber() {
        /*
         * The full ladder. Comparing the suffixes as text would get the stages right
         * by accident of the alphabet and the numbers wrong every time.
         */
        String[] ascending = {
                "1.2.2-alpha", "1.2.2-alpha.2", "1.2.2-alpha.4", "1.2.2-alpha.10",
                "1.2.2-beta", "1.2.2-beta.3", "1.2.2-rc", "1.2.2-rc.4", "1.2.2",
        };

        for (int i = 1; i < ascending.length; i++) {
            Version older = Version.parse(ascending[i - 1]);
            Version newer = Version.parse(ascending[i]);
            assertTrue(older.isOlderThan(newer), ascending[i - 1] + " should precede " + ascending[i]);
        }
    }

    @Test
    void aTwoDigitIterationIsNotSortedAsText() {
        /* The specific failure of a lexical comparison: "alpha.10" < "alpha.2". */
        assertTrue(Version.parse("1.0.0-alpha.2").isOlderThan(Version.parse("1.0.0-alpha.10")));
    }

    @Test
    void stagesAreParsedRegardlessOfSeparatorOrCase() {
        /*
         * Lenient on input because a version string comes from a manifest somebody
         * typed. Consistency is enforced on output by canonical(), not by rejecting
         * a spelling that is perfectly unambiguous.
         */
        assertEquals(Version.Stage.ALPHA, Version.parse("1.0.0-alpha.2").stage());
        assertEquals(2, Version.parse("1.0.0-alpha.2").stageNumber());
        assertEquals(2, Version.parse("1.0.0-alpha2").stageNumber());
        assertEquals(2, Version.parse("1.0.0-ALPHA-2").stageNumber());
        assertEquals(Version.Stage.RC, Version.parse("1.0.0-rc.1").stage());
        assertEquals(Version.Stage.BETA, Version.parse("1.0.0-Beta").stage());
        assertEquals(0, Version.parse("1.0.0-beta").stageNumber(),
                "a bare stage precedes its first numbered iteration");

        /* However it was written, the same pre-release is the same version. */
        assertEquals(Version.parse("1.0.0-alpha.2"), Version.parse("1.0.0-alpha2"));
        assertEquals(Version.parse("1.0.0-alpha.2"), Version.parse("1.0.0-ALPHA-2"));
    }

    @Test
    void canonicalFormIsDotSeparatedWhileToStringPreservesTheInput() {
        assertEquals("1.4.0-beta.2", Version.parse("1.4.0-beta2").canonical());
        assertEquals("1.4.0-beta.2", Version.parse("1.4.0-BETA-2").canonical());
        assertEquals("1.4.0-beta.0", Version.parse("1.4.0-beta").canonical());
        assertEquals("1.4.0", Version.parse("1.4.0+a1b2c3d").canonical(),
                "build metadata is not part of the release identity");
        assertEquals("1.2.0", Version.parse("1.2").canonical());

        assertEquals("1.4.0-beta2", Version.parse("1.4.0-beta2").toString(),
                "a manifest string should round-trip as written");
    }

    @Test
    void anUnrecognisedSuffixSortsBeforeEveryKnownStage() {
        /*
         * Conservative on purpose: an unknown suffix can only make a build look older
         * than it is, which fails towards refusing an upgrade rather than applying an
         * untested one.
         */
        assertEquals(Version.Stage.UNKNOWN, Version.parse("1.0.0-snapshot").stage());
        assertTrue(Version.parse("1.0.0-snapshot").isOlderThan(Version.parse("1.0.0-alpha")));
        assertTrue(Version.parse("1.0.0-snapshot").isOlderThan(Version.parse("1.0.0")));
    }

    @Test
    void buildMetadataDoesNotAffectOrdering() {
        /*
         * Two builds of the same release are the same release. Read as a pre-release
         * instead, "1.2.3+a1b2c3d" would rank below the 1.2.3 it is a build of.
         */
        assertEquals(Version.parse("1.2.3"), Version.parse("1.2.3+a1b2c3d"));
        assertEquals(Version.parse("1.2.3-rc.1"), Version.parse("1.2.3-rc.1+a1b2c3d"));
        assertEquals(Version.parse("1.2.3").hashCode(), Version.parse("1.2.3+a1b2c3d").hashCode());
        assertFalse(Version.parse("1.2.3+a1b2c3d").isOlderThan(Version.parse("1.2.3")));
    }

    @Test
    void equalPreReleasesHashAlike() {
        assertEquals(Version.parse("1.0.0-alpha2").hashCode(),
                Version.parse("1.0.0-alpha.2").hashCode());
    }

    @Test
    void aMalformedVersionIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> Version.parse("one.two"));
        assertThrows(IllegalArgumentException.class, () -> Version.parse(""));
        assertThrows(IllegalArgumentException.class, () -> Version.parse("-1.0.0"));
    }

    // ===============================================================
    // VersionRange
    // ===============================================================

    @Test
    void rangesAcceptTheVersionsTheyName() {
        assertTrue(VersionRange.parse("*").contains("9.9.9"));
        assertTrue(VersionRange.parse("1.2.3").contains("1.2.3"));
        assertFalse(VersionRange.parse("1.2.3").contains("1.2.4"));
        assertTrue(VersionRange.parse(">=1.2.3").contains("1.2.3"));
        assertTrue(VersionRange.parse(">=1.2.3").contains("2.0.0"));
        assertFalse(VersionRange.parse(">1.2.3").contains("1.2.3"));
        assertTrue(VersionRange.parse("<=1.2.3").contains("1.0.0"));
        assertFalse(VersionRange.parse("<1.2.3").contains("1.2.3"));
    }

    @Test
    void aFloorAtAReleaseExcludesItsPreReleases() {
        /*
         * The ordering rule, stated where a dependency range meets it. A pre-release is on
         * the way to its release rather than at it, so ">=1.0.0" must reject "1.0.0-alpha"
         * — which is what obliges an addon targeting a pre-release engine to say so.
         */
        assertFalse(VersionRange.parse(">=1.0.0").contains("1.0.0-alpha"));
        assertTrue(VersionRange.parse("<1.0.0").contains("1.0.0-alpha"));
        assertTrue(VersionRange.parse(">=1.0.0-alpha").contains("1.0.0-alpha"));
        assertTrue(VersionRange.parse("*").contains("99.0.0-alpha"));
    }

    @Test
    void theCaretRangeStopsAtTheNextBreakingRelease() {
        VersionRange range = VersionRange.parse("^1.2.3");

        assertTrue(range.contains("1.2.3"));
        assertTrue(range.contains("1.9.0"), "additive releases within the major stay compatible");
        assertFalse(range.contains("1.2.2"), "older than what the addon needs");
        assertFalse(range.contains("2.0.0"), "a new major may have removed what it uses");
    }

    // ===============================================================
    // Compatibility
    // ===============================================================

    @Test
    void aFormatJudgesEveryOutcomeDistinctly() {
        assertEquals(Compatibility.CURRENT, EVOLVED.check(3));
        assertEquals(Compatibility.UPGRADABLE, EVOLVED.check(2));
        assertEquals(Compatibility.UPGRADABLE, EVOLVED.check(1));
        assertEquals(Compatibility.TOO_NEW, EVOLVED.check(4));

        FormatVersion narrowed = FormatVersion.register(
                Identifier.of("test:narrowed"), "narrowed", 5, 3);
        assertEquals(Compatibility.TOO_OLD, narrowed.check(2));
    }

    @Test
    void everyFailureNamesItsOwnRemedy() {
        String tooNew = EVOLVED.describeFailure(9, Compatibility.TOO_NEW);
        String tooOld = FormatVersion.register(Identifier.of("test:old"), "old", 5, 3)
                .describeFailure(1, Compatibility.TOO_OLD);

        assertTrue(tooNew.contains("Update the engine"), tooNew);
        assertTrue(tooOld.contains("older engine"), tooOld);
    }

    @Test
    void aFormatThatCannotBeReadThrowsRatherThanReturning() {
        assertEquals(2, EVOLVED.require(2));
        assertThrows(IllegalArgumentException.class, () -> EVOLVED.require(4));
    }

    @Test
    void aFormatCannotBeRedefinedWithDifferentVersions() {
        assertThrows(IllegalArgumentException.class,
                () -> FormatVersion.register(Identifier.of("test:simple"), "simple", 7, 1));

        /* Registering the same definition twice is fine and returns the original. */
        assertSame(SIMPLE, FormatVersion.register(Identifier.of("test:simple"), "simple", 1, 1));
    }

    @Test
    void anImpossibleReadableRangeIsRefused() {
        assertThrows(IllegalArgumentException.class,
                () -> FormatVersion.register(Identifier.of("test:bad"), "bad", 2, 5));
        assertThrows(IllegalArgumentException.class,
                () -> FormatVersion.register(Identifier.of("test:bad2"), "bad2", 0, 0));
    }

    // ===============================================================
    // Scope
    // ===============================================================

    @Test
    void anAssetFormatNeverReachesASaveManifest() {
        /*
         * The load-bearing property of the whole scope idea. A model lives in the game
         * archive and is never written into a save, so recording its revision would
         * describe something the save does not contain - and because a revision outside
         * range refuses to open a world, it would make a world unopenable because of a
         * file that is not in it.
         */
        FormatVersion asset = FormatVersion.register(
                Identifier.of("test:an_asset"), "an asset", 4, 1, FormatVersion.Scope.ASSET);

        assertFalse(VersionManifest.current().versions().containsKey(asset.id()),
                "an asset format was written into the save manifest");
        assertTrue(VersionManifest.current().versions().containsKey(SIMPLE.id()),
                "and a save format was not");
    }

    @Test
    void formatsCanBeListedByScope() {
        FormatVersion asset = FormatVersion.register(
                Identifier.of("test:listed_asset"), "listed", 1, 1, FormatVersion.Scope.ASSET);

        assertTrue(FormatVersion.allOf(FormatVersion.Scope.ASSET).contains(asset));
        assertFalse(FormatVersion.allOf(FormatVersion.Scope.SAVE).contains(asset));
        assertTrue(FormatVersion.all().contains(asset), "and everything is still listable");
    }

    @Test
    void aFormatDefaultsToBeingPartOfASave() {
        assertEquals(FormatVersion.Scope.SAVE, SIMPLE.scope(),
                "the four-argument form is what save formats use and must not change meaning");
    }

    @Test
    void aFormatCannotBeRedefinedWithADifferentScope() {
        /*
         * The same identifier meaning a save format in one place and an asset format in
         * another would put it in or out of the manifest depending on class-loading
         * order, which is the kind of bug that reproduces on one machine in four.
         */
        FormatVersion.register(Identifier.of("test:scoped"), "scoped", 1, 1,
                FormatVersion.Scope.ASSET);

        assertThrows(IllegalArgumentException.class,
                () -> FormatVersion.register(Identifier.of("test:scoped"), "scoped", 1, 1,
                        FormatVersion.Scope.SAVE));
    }

    @Test
    void anAssetIsToldToReExportWhereASaveIsToldToSaveForward() {
        /*
         * You cannot open a .strentity in an older engine and save it forward, and
         * telling somebody to try is worse than saying nothing. The remedy follows the
         * scope because it is the scope that decides what is possible.
         */
        FormatVersion save = FormatVersion.register(
                Identifier.of("test:remedy_save"), "a save", 5, 3);
        FormatVersion asset = FormatVersion.register(
                Identifier.of("test:remedy_asset"), "an asset", 5, 3,
                FormatVersion.Scope.ASSET);

        assertTrue(save.explain(1, Compatibility.TOO_OLD).contains("save it forward"));
        assertTrue(asset.explain(1, Compatibility.TOO_OLD).contains("Re-export"));

        assertTrue(save.explain(9, Compatibility.TOO_NEW).contains("opening this save"));
        assertTrue(asset.explain(9, Compatibility.TOO_NEW).contains("re-export"));
    }

    @Test
    void theBareExplanationCarriesNoLogPrefixSoAReaderCanFoldItIn() {
        /*
         * Every format reader in the engine names the file it was reading and throws its
         * own exception type. Both are worth keeping, so this returns only the half that
         * is FormatVersion's to say.
         */
        String bare = EVOLVED.explain(9, Compatibility.TOO_NEW);
        String prefixed = EVOLVED.describeFailure(9, Compatibility.TOO_NEW);

        assertFalse(bare.startsWith("["), bare);
        assertTrue(bare.startsWith("is version 9"), bare);
        assertTrue(prefixed.contains(bare), "the prefixed form is the bare one with a heading");
    }

    // ===============================================================
    // Manifest
    // ===============================================================

    @Test
    void aManifestReportsEveryProblemNotJustTheFirst() {
        /*
         * A save two releases ahead has several formats out of range. Reporting only
         * the first turns one upgrade into a sequence of failed attempts.
         */
        Map<Identifier, Integer> recorded = new LinkedHashMap<>();
        recorded.put(SIMPLE.id(), 1);
        recorded.put(EVOLVED.id(), 99);
        recorded.put(Identifier.of("myaddon:machine"), 4);

        VersionReport report = VersionManifest.of(recorded).inspect();

        assertFalse(report.isReadable());
        assertEquals(2, report.problems().size());
        assertTrue(report.isFromNewerBuild());
        assertEquals(1, report.withVerdict(Compatibility.TOO_NEW).size());
        assertEquals(1, report.withVerdict(Compatibility.UNKNOWN).size(),
                "a format from an addon that is not installed must be reported, not ignored");
    }

    @Test
    void aManifestOfCurrentFormatsIsSilent() {
        VersionReport report = VersionManifest.current().inspect();

        assertTrue(report.isReadable());
        assertFalse(report.needsUpgrade());
        assertEquals("", report.describe(),
                "a caller should be able to log the description unconditionally");
    }

    @Test
    void aManifestFlagsWhatWillBeUpgraded() {
        VersionReport report = VersionManifest.of(Map.of(EVOLVED.id(), 1)).inspect();

        assertTrue(report.isReadable());
        assertTrue(report.needsUpgrade());
        assertTrue(report.describe().contains("out of date"), report.describe());
    }

    @Test
    void aManifestSurvivesTheRoundTripThroughAContainer() {
        VersionManifest original = VersionManifest.current();

        DataContainer holder = original.writeTo(DataContainer.create().putInt("other", 1));
        VersionManifest restored =
                VersionManifest.readFrom(DataContainer.decode(holder.encode()));

        assertEquals(original, restored);
    }

    @Test
    void strippingLeavesOnlyTheCallersOwnData() {
        DataContainer holder = DataContainer.create().putString("myaddon:key", "value");
        VersionManifest.current().writeTo(holder);

        VersionManifest.stripFrom(holder);

        assertEquals(1, holder.size());
        assertEquals("value", holder.getString("myaddon:key"));
    }

    @Test
    void aSaveWithoutAManifestReadsAsEmptyRatherThanFailing() {
        VersionManifest manifest = VersionManifest.readFrom(DataContainer.create());

        assertTrue(manifest.isEmpty());
        assertTrue(manifest.inspect().isReadable(),
                "a save predating manifests is not thereby incompatible");
    }

    // ===============================================================
    // Migrations
    // ===============================================================

    @Test
    void aChainRunsEveryStepInOrder() {
        FormatVersion format = FormatVersion.register(
                Identifier.of("test:chain"), "chain", 3, 1);
        DataMigrations.register(format, 1, data -> data.renameKey("speed", "throughput"));
        DataMigrations.register(format, 2, data -> data.putInt("tier", 1));

        DataContainer stored = DataContainer.create().putInt("speed", 42);
        DataContainer upgraded = DataMigrations.upgrade(format, 1, stored);

        assertFalse(upgraded.contains("speed"));
        assertEquals(42, upgraded.getInt("throughput"));
        assertEquals(1, upgraded.getInt("tier"));
    }

    @Test
    void aChainStartingPartWayRunsOnlyTheRemainingSteps() {
        FormatVersion format = FormatVersion.register(
                Identifier.of("test:partial"), "partial", 3, 1);
        DataMigrations.register(format, 1, data -> data.putBoolean("ranFirst", true));
        DataMigrations.register(format, 2, data -> data.putBoolean("ranSecond", true));

        DataContainer upgraded =
                DataMigrations.upgrade(format, 2, DataContainer.create());

        assertFalse(upgraded.contains("ranFirst"));
        assertTrue(upgraded.getBoolean("ranSecond"));
    }

    @Test
    void currentDataIsReturnedUntouched() {
        DataContainer stored = DataContainer.create().putInt("x", 1);
        assertSame(stored, DataMigrations.upgrade(EVOLVED, 3, stored));
    }

    @Test
    void migratingSomethingUnreadableFailsWithTheFormatsOwnMessage() {
        assertThrows(IllegalArgumentException.class,
                () -> DataMigrations.upgrade(EVOLVED, 99, DataContainer.create()));
    }

    @Test
    void aGapInTheChainIsReportedBeforeASaveNeedsIt() {
        FormatVersion format = FormatVersion.register(
                Identifier.of("test:gappy"), "gappy", 4, 1);
        DataMigrations.register(format, 1, data -> data);
        DataMigrations.register(format, 3, data -> data);

        assertEquals(java.util.List.of(2), DataMigrations.missingSteps(format),
                "a missing step should be findable at startup, not when a save needs it");

        assertThrows(IllegalArgumentException.class,
                () -> DataMigrations.upgrade(format, 1, DataContainer.create()));
    }

    @Test
    void aStepOutsideTheReadableRangeIsRefusedAtRegistration() {
        assertThrows(IllegalArgumentException.class,
                () -> DataMigrations.register(SIMPLE, 1, data -> data));
        assertThrows(IllegalArgumentException.class,
                () -> DataMigrations.register(EVOLVED, 3, data -> data));
    }

    @Test
    void aStepMustNotDiscardKeysItDoesNotUnderstand() {
        /*
         * Documents the contract by demonstrating the failure it warns about: a step
         * that builds a fresh container silently loses data belonging to addons that
         * are not installed.
         */
        FormatVersion format = FormatVersion.register(
                Identifier.of("test:lossy"), "lossy", 2, 1);
        DataMigrations.register(format, 1,
                data -> DataContainer.create().putInt("kept", data.getInt("kept")));

        DataContainer stored = DataContainer.create()
                .putInt("kept", 1)
                .putString("myaddon:other", "would be lost");

        DataContainer upgraded = DataMigrations.upgrade(format, 1, stored);

        assertEquals(1, upgraded.getInt("kept"));
        assertFalse(upgraded.contains("myaddon:other"),
                "a step that rebuilds rather than mutates loses unknown keys — hence the contract");
    }
}
