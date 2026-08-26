package engine.strata.server.command;

// ===============================================================
// Command
// ===============================================================

/** What a node does once its line has parsed and its permission has passed. */
@FunctionalInterface
public interface Command {

    void run(CommandContext context);
}
