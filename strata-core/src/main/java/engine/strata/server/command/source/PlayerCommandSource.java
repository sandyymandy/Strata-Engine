package engine.strata.server.command.source;

import engine.strata.server.PlayerSession;
import engine.strata.server.command.CommandSource;

// ===============================================================
// PlayerCommandSource
// ===============================================================

/**
 * A player, as far as a command is concerned.
 *
 * <p>Level zero, and not because a player is distrusted so much as because nothing yet
 * establishes who they are. Identity is what fills this in; until it does, a player
 * reaches the commands that ask nothing of anybody and no others.
 */
public final class PlayerCommandSource implements CommandSource {

    private final PlayerSession session;

    public PlayerCommandSource(PlayerSession session) {
        this.session = session;
    }

    /**
     * The one method identity will change, and the whole of what it will change.
     */
    @Override
    public int permissionLevel() {
        return LEVEL_ALL;
    }

    @Override
    public String name() {
        return session.displayName();
    }

    @Override
    public void sendMessage(String message) {
        session.sendSystemMessage(message);
    }
}
