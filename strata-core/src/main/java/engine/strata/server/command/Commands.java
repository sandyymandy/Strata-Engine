package engine.strata.server.command;

import engine.strata.server.command.argument.ArgumentType;
// ===============================================================
// Commands
// ===============================================================

/** Where a declared tree starts reading like one. */
public final class Commands {

    private Commands() {
    }

    public static LiteralNode literal(String name) {
        return new LiteralNode(name);
    }

    public static <T> ArgumentNode<T> argument(String name, ArgumentType<T> type) {
        return new ArgumentNode<>(name, type);
    }
}
