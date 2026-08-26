package engine.strata.server.command;

// ===============================================================
// CommandSource
// ===============================================================

/**
 * Whoever is asking: what they are allowed to do, and where their answer goes.
 *
 * <p>The console is one and a player is another, and a command written against this does
 * not care which it has. Otherwise every command runnable from both places is written
 * twice, and the two copies drift.
 *
 * <p>Output belongs here rather than being returned. A command that logged its answer
 * would be one a player cannot run; a command that returned a string would be one that
 * cannot say two things, or nothing.
 */
public interface CommandSource {

    /** What anyone may run, including a player nobody has identified. */
    int LEVEL_ALL = 0;

    /**
     * What only the machine's owner may run.
     *
     * <p>The console holds this by construction rather than by trust: whoever can type
     * into the process can already stop it, edit its config and delete its world, so a
     * permission check against the console is theatre. A player reaches it only once
     * identity exists to say so.
     */
    int LEVEL_OWNER = 4;

    /** @return this source's level, which identity will decide for players. */
    int permissionLevel();

    /** @return a name for logs and for {@code list}-style output. */
    String name();

    void sendMessage(String message);

    default boolean canUse(int requiredLevel) {
        return permissionLevel() >= requiredLevel;
    }
}
