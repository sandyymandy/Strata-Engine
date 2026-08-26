package engine.strata.common.config;

import engine.strata.api.registry.Identifier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// ConfigTest
// ===============================================================

/**
 * The four behaviours a config file has to have, each of which is a failure somebody has
 * had with one that did not.
 */
final class ConfigTest {

    @TempDir
    Path configs;

    private Path file;

    @BeforeEach
    void chooseAFile() {
        file = configs.resolve("test.properties");
    }

    private Config config() {
        return Config.at(Identifier.ofEngine("test"), file, "A test config.");
    }

    // ===============================================================
    // First run
    // ===============================================================

    @Test
    void aMissingFileIsWrittenWithItsDefaultsAndComments() throws Exception {
        Config config = config();
        ConfigOption<Integer> distance =
                config.declare(ConfigOption.ofInt("distance", 256, "How far to draw."));
        config.load();

        assertTrue(Files.isRegularFile(file), "a first run should leave a file to edit");
        String written = Files.readString(file, StandardCharsets.UTF_8);
        assertTrue(written.contains("distance=256"), written);
        assertTrue(written.contains("# How far to draw."),
                "an option's comment is what makes the file editable: " + written);
        assertEquals(256, config.get(distance));
    }

    @Test
    void whatWasSetIsWhatIsRead() throws Exception {
        Files.writeString(file, "distance=8\nname=world\nfast=true\nscale=0.5\n",
                StandardCharsets.UTF_8);

        Config config = config();
        ConfigOption<Integer> distance = config.declare(ConfigOption.ofInt("distance", 256, null));
        ConfigOption<String> name = config.declare(ConfigOption.ofString("name", "none", null));
        ConfigOption<Boolean> fast = config.declare(ConfigOption.ofBoolean("fast", false, null));
        ConfigOption<Double> scale = config.declare(ConfigOption.ofDouble("scale", 1.0, null));
        config.load();

        assertEquals(8, config.get(distance));
        assertEquals("world", config.get(name));
        assertEquals(true, config.get(fast));
        assertEquals(0.5, config.get(scale));
    }

    @Test
    void aValueSurvivesASaveAndAReload() {
        Config config = config();
        ConfigOption<Integer> distance = config.declare(ConfigOption.ofInt("distance", 256, null));
        config.load();
        config.set(distance, 12);
        config.save();

        Config reread = config();
        ConfigOption<Integer> again = reread.declare(ConfigOption.ofInt("distance", 256, null));
        reread.load();

        assertEquals(12, reread.get(again));
    }

    // ===============================================================
    // Bad input
    // ===============================================================

    /**
     * Down over a typo in one field is down for the wrong reason. The value falls back and
     * the log names the key; nothing throws.
     */
    @Test
    void anUnusableValueFallsBackToItsDefault() throws Exception {
        Files.writeString(file, "distance=sideways\n", StandardCharsets.UTF_8);

        Config config = config();
        ConfigOption<Integer> distance = config.declare(ConfigOption.ofInt("distance", 256, null));
        config.load();

        assertEquals(256, config.get(distance));
    }

    @Test
    void aBlankValueIsNotAValue() throws Exception {
        Files.writeString(file, "name=\n", StandardCharsets.UTF_8);

        Config config = config();
        ConfigOption<String> name = config.declare(ConfigOption.ofString("name", "fallback", null));
        config.load();

        assertEquals("fallback", config.get(name));
    }

    /**
     * Strictly, rather than through {@code Boolean.parseBoolean}, which answers false to
     * anything it does not recognise — so a typo would read as a deliberate "off".
     */
    @Test
    void aFlagThatIsNeitherTrueNorFalseFallsBackRatherThanReadingAsFalse() throws Exception {
        Files.writeString(file, "fast=yes\n", StandardCharsets.UTF_8);

        Config config = config();
        ConfigOption<Boolean> fast = config.declare(ConfigOption.ofBoolean("fast", true, null));
        config.load();

        assertEquals(true, config.get(fast), "'yes' is a mistake, not an instruction to disable");
    }

    // ===============================================================
    // Keys this build does not know
    // ===============================================================

    /**
     * An older build reading a newer file and writing it back must not delete what it did
     * not recognise, and a plugin's file must survive an engine that knows none of it.
     */
    @Test
    void unknownKeysSurviveASave() throws Exception {
        Files.writeString(file, "distance=8\nfrom_a_newer_build=keep me\n",
                StandardCharsets.UTF_8);

        Config config = config();
        config.declare(ConfigOption.ofInt("distance", 256, null));
        config.load();
        config.save();

        String written = Files.readString(file, StandardCharsets.UTF_8);
        assertTrue(written.contains("from_a_newer_build=keep me"),
                "a key this build does not know was deleted by writing the file: " + written);
    }

    // ===============================================================
    // Declaring
    // ===============================================================

    @Test
    void theSameKeyDeclaredTwiceFails() {
        Config config = config();
        config.declare(ConfigOption.ofInt("distance", 1, null));

        assertThrows(IllegalStateException.class,
                () -> config.declare(ConfigOption.ofInt("distance", 2, null)));
    }

    @Test
    void aFileThatCannotBeParsedLeavesEverythingAtItsDefault() throws Exception {
        Files.writeString(file, "this line has no equals sign\n# and this is a comment\n",
                StandardCharsets.UTF_8);

        Config config = config();
        ConfigOption<Integer> distance = config.declare(ConfigOption.ofInt("distance", 256, null));
        config.load();

        assertEquals(256, config.get(distance));
    }
}
