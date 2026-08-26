package engine.strata.server.command.argument;

import engine.strata.server.command.CommandContext;
import engine.strata.server.command.CommandException;
import java.util.List;

// ===============================================================
// ArgumentType
// ===============================================================

/**
 * How one argument is read off a line, and what may be suggested for it.
 *
 * @param <T> what it parses to.
 */
public interface ArgumentType<T> {

    /**
     * Reads one value, leaving the cursor just past it.
     *
     * @throws CommandException if what is there is not one of these.
     */
    T parse(StringReader reader, CommandContext context);

    /**
     * @param partial what has been typed of this argument so far.
     * @return what it could be completed to, or empty when the set is not enumerable.
     */
    default List<String> suggest(CommandContext context, String partial) {
        return List.of();
    }
}
