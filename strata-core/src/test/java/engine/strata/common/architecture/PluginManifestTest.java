package engine.strata.common.architecture;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

// ===============================================================
// PluginManifestTest
// ===============================================================

/**
 * Checks that every class named in {@code strata.plugin.json} exists.
 *
 * <p>Entrypoints are declared as strings and resolved by reflection during boot, so
 * the compiler has nothing to say about them. Rename or move an entrypoint class and
 * the build stays green, every test passes, and the engine fails at startup with a
 * class-not-found on a name that no longer exists &mdash; discovered by running it,
 * which is the one thing an automated build does not do.
 *
 * <p>The package reorganisation that split {@code engine.strata.core} into
 * {@code common} and {@code client} did exactly this: the manifest kept pointing at
 * {@code engine.strata.core.bootstrap} through a completely clean build.
 */
final class PluginManifestTest {

    /** Any engine class name appearing as a string in the manifest. */
    private static final Pattern CLASS_NAME =
            Pattern.compile("\"(engine\\.[A-Za-z0-9_.]+)\"");

    @Test
    void everyClassNamedInTheManifestExists() {
        String manifest = readManifest();

        List<String> missing = new ArrayList<>();
        List<String> found = new ArrayList<>();

        Matcher matcher = CLASS_NAME.matcher(manifest);
        while (matcher.find()) {
            String className = matcher.group(1);
            found.add(className);
            try {
                Class.forName(className, false, PluginManifestTest.class.getClassLoader());
            } catch (ClassNotFoundException e) {
                missing.add(className);
            }
        }

        assertFalse(found.isEmpty(),
                "the manifest names no classes at all, so this test is checking nothing");

        if (!missing.isEmpty()) {
            fail("strata.plugin.json names classes that do not exist. The engine would fail "
                    + "at boot, not at build:" + System.lineSeparator() + "  "
                    + String.join(System.lineSeparator() + "  ", missing));
        }
    }

    @Test
    void theManifestDeclaresTheBasePluginIdTheLoaderRequires() {
        /*
         * The loader refuses to boot without a plugin declaring this id. It is a data
         * identifier rather than a package name, so it survives package moves — and
         * would equally survive being changed by accident, hence pinning it.
         */
        assertTrue(readManifest().contains("\"strata:core\""),
                "the loader's base-plugin check looks for the id 'strata:core'");
    }

    @Test
    void theManifestDeclaresBothTerminalStages() {
        /*
         * The stage keys are derived from interface names by regex (pinned in
         * EntrypointStageKeyTest); these are the other end of that join. A missing key
         * is not an error at boot — it is a stage that fires nothing, which on the
         * server side is a process that starts, loads everything and exits.
         */
        String manifest = readManifest();
        assertTrue(manifest.contains("\"client\""),
                "the client stage names no entrypoint, so a client boot would do nothing");
        assertTrue(manifest.contains("\"server\""),
                "the server stage names no entrypoint, so '--server' would boot and exit");
    }

    private static String readManifest() {
        Path fromModule = Path.of("src", "main", "resources", "strata.plugin.json");
        Path manifest = Files.isRegularFile(fromModule)
                ? fromModule
                : Path.of("strata-core", "src", "main", "resources", "strata.plugin.json");
        try {
            return Files.readString(manifest, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(
                    "Could not read " + manifest.toAbsolutePath(), e);
        }
    }
}
