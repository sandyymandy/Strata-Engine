package engine.strata.server.command;

import engine.strata.server.command.argument.StringReader;
import java.util.ArrayList;
import java.util.List;

// ===============================================================
// CommandNode
// ===============================================================

/**
 * One step of a command: a word to match or a value to read, what may follow it, and what
 * running it does.
 *
 * <p>The node is its own builder. Two class hierarchies for the same shape is how the
 * declared tree and the executed tree get to disagree, and there is nothing here a build
 * step would freeze that registration does not.
 */
public abstract class CommandNode {

    private final String name;
    private final List<CommandNode> children = new ArrayList<>();

    private int permissionLevel = CommandSource.LEVEL_ALL;
    private Command executor;

    protected CommandNode(String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException(
                    "A command node needs a name");
        }
        this.name = name;
    }

    // ===============================================================
    // Declaring
    // ===============================================================

    public CommandNode then(CommandNode child) {
        children.add(child);
        return this;
    }

    /** Sets the level required to run <em>this</em> node; children carry their own. */
    public CommandNode requires(int permissionLevel) {
        this.permissionLevel = permissionLevel;
        return this;
    }

    public CommandNode executes(Command executor) {
        this.executor = executor;
        return this;
    }

    // ===============================================================
    // Matching
    // ===============================================================

    /**
     * Reads this node's part of the line, leaving the cursor after it.
     *
     * @return {@code true} if this node matched, with any value recorded on the context.
     */
    abstract boolean parse(StringReader reader, CommandContext context);

    /** @return what this node could be, given what has been typed of it. */
    abstract List<String> suggest(CommandContext context, String partial);

    /** @return how this node reads in help and in an error, e.g. {@code <player>}. */
    abstract String usage();

    // ===============================================================
    // Access
    // ===============================================================

    public String name() {
        return name;
    }

    public List<CommandNode> children() {
        return children;
    }

    public int permissionLevel() {
        return permissionLevel;
    }

    public Command executor() {
        return executor;
    }
}
