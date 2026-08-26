package engine.strata.common.architecture;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import engine.strata.api.version.Version;
import engine.strata.api.version.VersionRange;
import engine.strata.loader.BuildInfo;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The engine's own version, and the three places it has to reach.
 *
 * <p>It is declared once, by {@code version} in the root build.gradle. From there the
 * build generates {@link BuildInfo} and filters {@code strata.plugin.json}, so a bump is
 * one edit. This test is what keeps that true: all three were hand-maintained before, and
 * two of them had already drifted.
 *
 * <p>The drift mattered because the copies are not interchangeable. Plugin dependency
 * resolution compares a range against the version in the <em>descriptor</em> — never
 * against {@link BuildInfo} — so a descriptor saying {@code 0.1.0} while the engine built
 * as {@code 0.1.0-alpha} meant an addon declaring {@code >=0.1.0} resolved against a
 * version the engine does not build.
 */
final class EngineVersionTest {

    @Test
    void theVersionIsSomethingTheRangeSyntaxCanCompare() {
        /*
         * Every other assertion here rests on this one. A version that will not parse
         * makes every dependency range unsatisfiable, which presents at boot as every
         * addon being incompatible at once.
         */
        Version parsed = Version.parse(BuildInfo.VERSION);

        assertNotNull(parsed);
        assertTrue(VersionRange.parse("*").contains(BuildInfo.VERSION),
                BuildInfo.VERSION + " does not satisfy the range that accepts anything");
    }

    @Test
    void theBasePluginDescriptorDeclaresTheVersionTheEngineWasBuiltAs() {
        assertEquals(BuildInfo.VERSION, descriptorVersion(),
                "the base plugin's declared version is what dependency resolution compares "
                        + "against, so it has to be the version this build actually is");
    }

    @Test
    void theBuildDeclaresTheVersionEverythingElseIsDerivedFrom() {
        assertEquals(buildScriptVersion(), BuildInfo.VERSION,
                "BuildInfo is generated from the build script; if these differ the "
                        + "generator is not running");
    }

    @Test
    void theDescriptorCarriesNoUnsubstitutedToken() {
        /*
         * The descriptor holds a token that processResources replaces. Read straight from
         * the source tree it is still a token, and a build that failed to filter it would
         * ship that token as the version — which parses as nothing and fails every range.
         */
        assertFalse(descriptorVersion().contains("@"),
                "the version token was not substituted: " + descriptorVersion());
    }

    @Test
    void aPreReleaseEngineIsNotSatisfiedByAFloorAtItsOwnRelease() {
        /*
         * Stated here against the version dependency resolution actually reads, rather
         * than against a constant that merely ought to match it. This is the trap the
         * Implementation Guide 5.1 warns addon authors about, and until the descriptor
         * was derived it was a warning about something that was not true of the engine.
         */
        String declared = descriptorVersion();
        if (Version.parse(declared).isPreRelease()) {
            String release = declared.substring(0, declared.indexOf('-'));
            assertFalse(VersionRange.parse(">=" + release).contains(declared),
                    "a pre-release precedes its release, so >=" + release
                            + " must not accept " + declared);
            assertTrue(VersionRange.parse(">=" + declared).contains(declared));
        }
    }

    // ===============================================================
    // Reading the three declarations
    // ===============================================================

    /**
     * The version in the base plugin descriptor, as the loader sees it — off the
     * classpath, so it is the filtered copy rather than the tokenised source.
     */
    private static String descriptorVersion() {
        try (InputStream stream = EngineVersionTest.class.getClassLoader()
                .getResourceAsStream("strata.plugin.json")) {
            assertNotNull(stream, "strata.plugin.json is missing from the classpath");
            JsonObject root = JsonParser.parseReader(
                    new InputStreamReader(stream, StandardCharsets.UTF_8)).getAsJsonObject();
            return root.get("version").getAsString();
        } catch (IOException e) {
            throw new AssertionError("could not read strata.plugin.json", e);
        }
    }

    /**
     * The {@code version} line in the root build script, which is the one place to edit.
     *
     * <p>Both candidates are tried because the working directory is the module's when
     * Gradle runs the tests and the repository root when an IDE does. A module's own build
     * script exists either way and declares no top-level version, so the one that matches
     * is the root's.
     */
    private static String buildScriptVersion() {
        Pattern declaration = Pattern.compile("(?m)^version\\s*=\\s*'([^']+)'");

        for (Path candidate : new Path[] {Path.of("build.gradle"),
                                          Path.of("..", "build.gradle")}) {
            if (!Files.isRegularFile(candidate)) {
                continue;
            }
            String source;
            try {
                source = Files.readString(candidate);
            } catch (IOException e) {
                throw new AssertionError("could not read " + candidate, e);
            }
            Matcher matcher = declaration.matcher(source);
            if (matcher.find()) {
                return matcher.group(1);
            }
        }

        throw new AssertionError("no build.gradle declares a top-level version; if the "
                + "declaration moved, this test has to be told where");
    }
}
