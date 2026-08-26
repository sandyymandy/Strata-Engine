package engine.strata.common.asset;

import engine.strata.api.version.Compatibility;
import engine.strata.api.version.FormatVersion;
import engine.strata.api.version.VersionManifest;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// AssetVersionTest
// ===============================================================

/**
 * The authored formats, and the two ways their versions can quietly go wrong.
 *
 * <p>The first is <b>an asset format reaching a save</b>. A model lives in the game
 * archive and is never written into a world, so recording its revision in the save
 * manifest would describe something the save does not contain — and because a
 * revision outside range refuses to open a world, it would make a world unopenable
 * because of a file that is not in it.
 *
 * <p>The second is <b>the exporter and the engine drifting apart</b>. Both ends
 * declare these numbers, in two languages, in two files nobody edits together.
 * Bumping one and forgetting the other produces an engine that refuses every file a
 * current exporter writes, or worse, one that reads a newer file as though it were
 * current. That is what the plugin comparison below exists to catch, and it is the
 * only test in the tree that reads the exporter's source.
 */
final class AssetVersionTest {

    /** Where the toolkit lives, as the build copies it onto the classpath. */
    private static final String PLUGIN = "tools/BlockBench Plugin/strata_engine_tool_kit.js";

    // ===============================================================
    // Scope
    // ===============================================================

    @Test
    void noAssetFormatIsRecordedInASave() {
        AssetVersion.touch();

        for (FormatVersion format : FormatVersion.allOf(FormatVersion.Scope.ASSET)) {
            assertFalse(VersionManifest.current().versions().containsKey(format.id()),
                    format.id() + " was written into the save manifest; a world would then"
                            + " refuse to open over a file it does not contain");
        }
    }

    @Test
    void everyAssetFormatDeclaresItselfAsOne() {
        AssetVersion.touch();

        for (FormatVersion format : new FormatVersion[] {
                AssetVersion.ENTITY_MODEL, AssetVersion.ENTITY_SKIN,
                AssetVersion.ENTITY_ANIMATION, AssetVersion.ANIMATION_GRAPH,
                AssetVersion.PROP_MODEL, AssetVersion.BLOCK_MATERIAL}) {
            assertEquals(FormatVersion.Scope.ASSET, format.scope(), format.id().toString());
        }
    }

    @Test
    void touchingRegistersEverythingSoADiagnosticSeesTheWholeTable() {
        /*
         * A constant registers when its class initialises, and a class initialises when
         * something touches it. Without this, a listing produced before any asset had
         * been loaded would be empty and look like a build that reads nothing.
         */
        AssetVersion.touch();

        assertTrue(FormatVersion.allOf(FormatVersion.Scope.ASSET).size() >= 6,
                "expected every declared asset format to be registered, found "
                        + FormatVersion.allOf(FormatVersion.Scope.ASSET));
    }

    @Test
    void anAssetIsToldToReExportRatherThanToSaveForward() {
        String tooNew = AssetVersion.ENTITY_MODEL.explain(9000, Compatibility.TOO_NEW);
        String tooOld = AssetVersion.ENTITY_MODEL.explain(1, Compatibility.TOO_OLD);

        assertTrue(tooNew.contains("re-export"), tooNew);
        assertTrue(tooOld.contains("Re-export"), tooOld);
        assertFalse(tooOld.contains("save it forward"),
                "you cannot open a model in an older engine and save it forward: " + tooOld);
    }

    // ===============================================================
    // Agreement with the exporter
    // ===============================================================

    @Test
    void theExporterAndTheEngineAgreeOnEveryFormatVersion() throws IOException {
        String plugin = pluginSource();

        assertEquals(AssetVersion.ENTITY_MODEL.current(),
                constant(plugin, "STRATA_BINARY_VERSION"),
                "the toolkit writes a .strentity version the engine does not call current");
        assertEquals(AssetVersion.ENTITY_ANIMATION.current(),
                constant(plugin, "STRATA_ANIM_VERSION"),
                "the toolkit writes a .stranim version the engine does not call current");
        assertEquals(AssetVersion.ENTITY_SKIN.current(),
                constant(plugin, "STRATA_SKIN_FORMAT_VERSION"),
                "the toolkit writes a .strskin version the engine does not call current");
        assertEquals(AssetVersion.PROP_MODEL.current(),
                constant(plugin, "STRATA_PROP_VERSION"),
                "the toolkit writes a .strprop version the engine does not call current");
        assertEquals(AssetVersion.BLOCK_MATERIAL.current(),
                constant(plugin, "STRATA_MATERIAL_VERSION"),
                "the toolkit writes a .strmat version the engine does not call current");
    }

    @Test
    void whatTheExporterWritesIsAlwaysReadable() {
        /*
         * The same agreement stated as the property that actually matters. A build must
         * be able to read the files its own toolkit produces; anything else is a broken
         * release regardless of which side moved.
         */
        for (FormatVersion format : new FormatVersion[] {
                AssetVersion.ENTITY_MODEL, AssetVersion.ENTITY_SKIN,
                AssetVersion.ENTITY_ANIMATION, AssetVersion.PROP_MODEL,
                AssetVersion.BLOCK_MATERIAL}) {
            assertEquals(Compatibility.CURRENT, format.check(format.current()),
                    format.id() + " cannot read what it says it writes");
        }
    }

    @Test
    void everyFormatCanReadBackAtLeastAsFarAsItWrites() {
        for (FormatVersion format : FormatVersion.allOf(FormatVersion.Scope.ASSET)) {
            assertTrue(format.oldestReadable() <= format.current(),
                    format.id() + " claims to read back further than it writes");
            assertTrue(format.check(format.oldestReadable()).isReadable(),
                    format.id() + " refuses the oldest version it claims to read");
        }
    }

    // ===============================================================
    // Helpers
    // ===============================================================

    @Test
    void theToolkitAndTheEngineAgreeOnWhichVersionCarriesTheArmatureFlag() {
        /*
         * One end reading the flag where the other reads bone bits would mean every
         * physics armature in a newly exported model arriving animation-driven, and
         * nothing would say so.
         */
        assertEquals(511, constantOf("STRATA_VERSION_WITH_ARMATURE_FLAGS"),
                "the toolkit writes the armature flag at a version the engine does not "
                        + "read it at");
    }

    private static int constantOf(String name) {
        try {
            return constant(pluginSource(), name);
        } catch (IOException unreadable) {
            throw new AssertionError("the toolkit source could not be read", unreadable);
        }
    }

    private static String pluginSource() throws IOException {
        try (InputStream stream = AssetVersionTest.class.getClassLoader()
                .getResourceAsStream(PLUGIN)) {
            assertNotNull(stream, PLUGIN + " is missing from the classpath");
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /**
     * Reads one {@code const NAME = <number>;} out of the toolkit.
     *
     * <p>A regular expression over JavaScript source, which is not a thing to be
     * proud of and is still the right tool: the alternative is a build step that
     * generates one from the other, and a pair of numbers checked by a test is a far
     * smaller thing to maintain than a code generator.
     */
    private static int constant(String source, String name) {
        Matcher matcher = Pattern.compile(
                "const\\s+" + Pattern.quote(name) + "\\s*=\\s*([0-9.]+)\\s*;").matcher(source);
        assertTrue(matcher.find(), "the toolkit no longer declares " + name
                + "; if it was renamed, this test has to be told");
        return (int) Float.parseFloat(matcher.group(1));
    }
}
