package engine.strata.server;

import engine.strata.common.util.CoreLogger;
import engine.strata.server.command.CommandException;
import engine.strata.server.command.CommandRegistry;
import engine.strata.server.command.CommandSource;
import engine.strata.server.command.source.ConsoleCommandSource;
import org.apache.logging.log4j.Logger;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

// ===============================================================
// ServerConsole
// ===============================================================

/**
 * Standard input, run through the command tree.
 *
 * <p>The console owns no commands of its own. It is one {@link CommandSource} among the
 * kinds there will be, and the only thing it knows that the tree does not is when to stop
 * reading.
 */
public final class ServerConsole {

    private static final Logger LOG = CoreLogger.get(ServerConsole.class);

    /** How often a console-less process checks whether the server is still running. */
    private static final long IDLE_POLL_MS = 500;

    private final Server server;
    private final CommandRegistry commands;
    private final CommandSource source = new ConsoleCommandSource();

    public ServerConsole(Server server, CommandRegistry commands) {
        this.server = server;
        this.commands = commands;
    }

    /**
     * Reads commands until told to stop, the input ends, or the server stops on its own.
     * Blocks the thread that calls it, which is the entry point's thread and has nothing
     * else to do.
     */
    public void run() {
        BufferedReader in = new BufferedReader(
                new InputStreamReader(System.in, StandardCharsets.UTF_8));
        LOG.info("Type 'help' for commands");

        while (server.isRunning() && !server.isStopRequested()) {
            String line;
            try {
                line = in.readLine();
            } catch (IOException closed) {
                line = null;
            }
            if (line == null) {
                /*
                 * No console: launched as a service, or from a runner that hands the
                 * process an empty stdin. Ending here would stop a server nobody asked to
                 * stop, so it waits for the shutdown hook instead.
                 */
                LOG.info("No console attached; running until the process is stopped");
                awaitStop();
                return;
            }
            execute(line);
        }
    }

    /**
     * Runs one line, reporting a failure to whoever typed it.
     *
     * <p>A command that throws must not end the console. An operator who mistypes an
     * argument is the ordinary case, and losing the only way to stop the server cleanly
     * over it would be the worst possible response.
     */
    private void execute(String line) {
        try {
            commands.execute(line, source, server);
        } catch (CommandException refused) {
            source.sendMessage(refused.describe(line.trim()));
        } catch (RuntimeException failed) {
            LOG.error("Command '{}' failed", line.trim(), failed);
        }
    }

    private void awaitStop() {
        while (server.isRunning() && !server.isStopRequested()) {
            try {
                Thread.sleep(IDLE_POLL_MS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }
}
