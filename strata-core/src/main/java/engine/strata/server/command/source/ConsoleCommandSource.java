package engine.strata.server.command.source;

import engine.strata.common.util.CoreLogger;
import engine.strata.server.command.CommandSource;
import org.apache.logging.log4j.Logger;

// ===============================================================
// ConsoleCommandSource
// ===============================================================

/**
 * Whoever is typing into the process.
 *
 * <p>Holds {@link CommandSource#LEVEL_OWNER} by construction rather than by trust: anyone
 * who can reach this stream can already stop the process, edit its config and delete its
 * world, so a permission check against it protects nothing. What the level is for is the
 * <em>other</em> sources, which have to be told apart from this one.
 */
public final class ConsoleCommandSource implements CommandSource {

    private static final Logger LOG = CoreLogger.get(ConsoleCommandSource.class);

    @Override
    public int permissionLevel() {
        return LEVEL_OWNER;
    }

    @Override
    public String name() {
        return "Console";
    }

    @Override
    public void sendMessage(String message) {
        LOG.info("{}", message);
    }
}
