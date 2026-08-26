package engine.strata.server.command;

import engine.strata.server.command.argument.StringReader;
import java.util.List;

// ===============================================================
// LiteralNode
// ===============================================================

/** A word that must appear exactly, which is what command names and sub-commands are. */
public final class LiteralNode extends CommandNode {

    LiteralNode(String name) {
        super(name);
    }

    @Override
    boolean parse(StringReader reader, CommandContext context) {
        int start = reader.cursor();
        if (reader.readWord().equals(name())) {
            return true;
        }
        reader.cursor(start);
        return false;
    }

    @Override
    List<String> suggest(CommandContext context, String partial) {
        return name().startsWith(partial) ? List.of(name()) : List.of();
    }

    @Override
    String usage() {
        return name();
    }
}
