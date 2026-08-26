package engine.strata.server.command.builtin;

import engine.strata.api.instance.InstancePaths;
import engine.strata.common.testsupport.TestRegistries;
import engine.strata.server.DedicatedServer;
import engine.strata.server.ServerConfig;
import engine.strata.server.command.CommandException;
import engine.strata.server.command.CommandRegistry;
import engine.strata.server.command.CommandSource;
import engine.strata.server.command.Commands;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// ServerCommandsTest
// ===============================================================

/**
 * The commands the engine ships, against a real server.
 *
 * <p>The tree itself is covered without one; what needs a server is what the commands
 * actually reach &mdash; the seed it opened, the players in it, and the difference between
 * asking it to stop and stopping it.
 */
final class ServerCommandsTest {

    private static final long SEED = 90210L;

    @TempDir
    Path instance;

    private DedicatedServer server;
    private CommandRegistry commands;
    private final List<String> output = new ArrayList<>();

    @BeforeEach
    void openAServer() {
        TestRegistries.install();
        InstancePaths.install(instance, instance.resolve("shaders"), instance.resolve("saves"));

        server = new DedicatedServer(new ServerConfig("127.0.0.1", 0, "Commands", SEED));
        server.start();
        commands = ServerCommands.create();
        output.clear();
    }

    @AfterEach
    void closeIt() {
        if (server != null) {
            server.stop();
        }
    }

    // ===============================================================
    // What they reach
    // ===============================================================

    @Test
    void seedReportsTheWorldTheServerOpened() {
        run("seed", owner());
        assertEquals(List.of("Seed: " + SEED), output);
    }

    @Test
    void listSaysSoWhenNobodyIsOnline() {
        run("list", owner());
        assertEquals(List.of("Nobody is online."), output);
    }

    @Test
    void saveWritesTheWorldAndSaysWhenItIsDone() {
        run("save", owner());
        assertEquals(2, output.size(), "save should say it started and that it finished");
        assertTrue(output.get(1).contains("Saved"));
    }

    /**
     * Asking is not stopping. The command runs on whoever's thread read it, and stopping
     * joins the tick thread before saving &mdash; which a player's command would be doing
     * from inside that very thread.
     */
    @Test
    void stopAsksRatherThanStopping() {
        run("stop", owner());

        assertTrue(server.isStopRequested(), "the server should have been asked to stop");
        assertTrue(server.isRunning(), "the command itself must not have torn the server down");
    }

    @Test
    void tpsReportsWhatTicksAreCosting() throws Exception {
        awaitATick();
        run("tps", owner());

        String reported = output.get(0);
        assertTrue(reported.startsWith("TPS "), reported);
        assertTrue(reported.contains("mean"), reported);
        assertTrue(reported.contains("worst"),
                "the worst tick is half of what makes the mean readable: " + reported);
    }

    // ===============================================================
    // Permission
    // ===============================================================

    @Test
    void aPlayerLevelSourceCannotStopTheServer() {
        CommandException refused =
                assertThrows(CommandException.class, () -> run("stop", player()));

        assertTrue(refused.getMessage().contains("not allowed"));
        assertFalse(server.isStopRequested(), "a refused stop must not have been requested");
    }

    @Test
    void helpOffersOnlyWhatTheSourceMayRun() {
        run("help", player());
        String forPlayer = output.get(0);

        assertTrue(forPlayer.contains("seed"), "a player may ask the seed: " + forPlayer);
        assertFalse(forPlayer.contains("stop"),
                "offering a command that answers 'not allowed' is a worse answer than "
                        + "not mentioning it: " + forPlayer);
    }

    // ===============================================================
    // Helpers
    // ===============================================================

    private void awaitATick() throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5_000;
        while (server.tickMonitor().sampled() == 0 && System.currentTimeMillis() < deadline) {
            Thread.sleep(2);
        }
        assertTrue(server.tickMonitor().sampled() > 0, "the server never ticked");
    }

    private void run(String line, CommandSource source) {
        commands.execute(line, source, server);
    }

    private CommandSource owner() {
        return new RecordingSource(CommandSource.LEVEL_OWNER);
    }

    private CommandSource player() {
        return new RecordingSource(CommandSource.LEVEL_ALL);
    }

    private final class RecordingSource implements CommandSource {

        private final int level;

        private RecordingSource(int level) {
            this.level = level;
        }

        @Override
        public int permissionLevel() {
            return level;
        }

        @Override
        public String name() {
            return "test";
        }

        @Override
        public void sendMessage(String message) {
            output.add(message);
        }
    }
}
