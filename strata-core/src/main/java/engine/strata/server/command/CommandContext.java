package engine.strata.server.command;

import engine.strata.server.Server;

import java.util.HashMap;
import java.util.Map;

// ===============================================================
// CommandContext
// ===============================================================

/**
 * One run of one command: who asked, what they are asking of, and what the arguments
 * parsed to.
 *
 * <p>The server is nullable so the tree can be parsed and tested without one. A command
 * that needs it says so by asking for it.
 */
public final class CommandContext {

    private final CommandSource source;
    private final Server server;
    private final CommandRegistry commands;
    private final Map<String, Object> arguments = new HashMap<>();

    public CommandContext(CommandSource source, Server server, CommandRegistry commands) {
        this.source = source;
        this.server = server;
        this.commands = commands;
    }

    public CommandSource source() {
        return source;
    }

    /** The tree this ran through, so a command can describe the others. */
    public CommandRegistry commands() {
        return commands;
    }

    /** @throws CommandException if this command needs a server and there is none. */
    public Server server() {
        if (server == null) {
            throw new CommandException("That command needs a running server");
        }
        return server;
    }

    public boolean hasServer() {
        return server != null;
    }

    void put(String name, Object value) {
        arguments.put(name, value);
    }

    /** @throws CommandException if the argument was never parsed, which is a wiring error. */
    public <T> T get(String name, Class<T> type) {
        Object value = arguments.get(name);
        if (!type.isInstance(value)) {
            throw new CommandException("No argument '" + name + "' of the expected type");
        }
        return type.cast(value);
    }

    public void reply(String message) {
        source.sendMessage(message);
    }
}
