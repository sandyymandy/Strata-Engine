package engine.strata.server.command;

import engine.strata.server.command.argument.ArgumentType;
import engine.strata.server.command.argument.StringReader;
import java.util.List;

// ===============================================================
// ArgumentNode
// ===============================================================

/**
 * A value read off the line and recorded under this node's name.
 *
 * @param <T> what the argument parses to.
 */
public final class ArgumentNode<T> extends CommandNode {

    private final ArgumentType<T> type;

    ArgumentNode(String name, ArgumentType<T> type) {
        super(name);
        if (type == null) {
            throw new IllegalArgumentException(
                    "Argument '" + name + "' needs a type");
        }
        this.type = type;
    }

    /**
     * A value that will not parse is not a match rather than an error, so a line can
     * still be tried against this node's siblings. Only when nothing matches does the
     * failure become the one reported.
     */
    @Override
    boolean parse(StringReader reader, CommandContext context) {
        int start = reader.cursor();
        try {
            context.put(name(), type.parse(reader, context));
            return true;
        } catch (CommandException notThisOne) {
            reader.cursor(start);
            return false;
        }
    }

    @Override
    List<String> suggest(CommandContext context, String partial) {
        return type.suggest(context, partial);
    }

    @Override
    String usage() {
        return "<" + name() + ">";
    }
}
