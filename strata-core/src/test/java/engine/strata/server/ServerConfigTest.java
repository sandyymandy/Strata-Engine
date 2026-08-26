package engine.strata.server;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// ServerConfigTest
// ===============================================================

/**
 * Covers the file an operator edits, including the cases where they edit it wrongly.
 * A server that refuses to start over a typo in one field is a server that is down for
 * the wrong reason.
 */
final class ServerConfigTest {

    @TempDir
    Path configs;

    @Test
    void aMissingFileIsWrittenWithTheDefaults() {
        Path file = configs.resolve(ServerConfig.FILE_NAME);

        ServerConfig config = ServerConfig.load(file);

        assertTrue(Files.isRegularFile(file), "the first run must leave a file to edit");
        assertEquals(ServerConfig.DEFAULT_HOST, config.host());
        assertEquals(ServerConfig.DEFAULT_PORT, config.port());
        assertEquals(ServerConfig.DEFAULT_WORLD, config.worldName());
    }

    @Test
    void theDefaultFileReadsBackAsTheDefaults() {
        Path file = configs.resolve(ServerConfig.FILE_NAME);
        ServerConfig written = ServerConfig.load(file);

        ServerConfig reread = ServerConfig.load(file);

        assertEquals(written.host(), reread.host());
        assertEquals(written.port(), reread.port());
        assertEquals(written.worldName(), reread.worldName());
    }

    @Test
    void whatWasSetIsWhatIsRead() throws Exception {
        Path file = write("""
                host=0.0.0.0
                port=25999
                world=Testing
                seed=1234
                """);

        ServerConfig config = ServerConfig.load(file);

        assertEquals("0.0.0.0", config.host());
        assertEquals(25999, config.port());
        assertEquals("Testing", config.worldName());
        assertEquals(1234L, config.seed());
    }

    @Test
    void aBlankSeedIsNotASeedOfZero() throws Exception {
        Path file = write("seed=" + System.lineSeparator());

        assertNotEquals(0L, ServerConfig.load(file).seed(),
                "a blank seed asks for a random world, not for world zero");
    }

    @Test
    void aSeedThatIsNotANumberIsStillTheSameWorldTwice() throws Exception {
        Path file = write("seed=hollow mountain" + System.lineSeparator());

        assertEquals(ServerConfig.load(file).seed(), ServerConfig.load(file).seed());
    }

    @Test
    void aPortThatIsNotANumberFallsBackRatherThanFailing() throws Exception {
        Path file = write("port=twenty" + System.lineSeparator());

        assertEquals(ServerConfig.DEFAULT_PORT, ServerConfig.load(file).port());
    }

    @Test
    void anEmptyFieldMeansTheDefaultRatherThanAnEmptyValue() throws Exception {
        Path file = write("host=" + System.lineSeparator() + "world=" + System.lineSeparator());

        ServerConfig config = ServerConfig.load(file);

        assertEquals(ServerConfig.DEFAULT_HOST, config.host());
        assertEquals(ServerConfig.DEFAULT_WORLD, config.worldName());
    }

    private Path write(String contents) throws Exception {
        Path file = configs.resolve(ServerConfig.FILE_NAME);
        Files.writeString(file, contents, StandardCharsets.UTF_8);
        return file;
    }
}
