package engine.strata.server.command.builtin;

import engine.strata.server.Server;
import engine.strata.server.TickMonitor;
import engine.strata.server.command.CommandContext;
import engine.strata.server.command.CommandNode;
import engine.strata.server.command.CommandRegistry;
import engine.strata.server.command.CommandSource;
import engine.strata.server.command.Commands;
import engine.strata.server.command.argument.ArgumentTypes;
import engine.strata.server.network.ServerPlayerEntity;

import java.util.ArrayList;
import java.util.List;

// ===============================================================
// ServerCommands
// ===============================================================

/** The commands the engine ships, and the levels they ask for. */
public final class ServerCommands {

    private ServerCommands() {
    }

    /** Builds a tree for one server. Per server, because the player argument resolves in one. */
    public static CommandRegistry create() {
        ArgumentTypes.touch();
        CommandRegistry commands = new CommandRegistry();

        commands.register(Commands.literal("help")
                .executes(ServerCommands::help));

        commands.register(Commands.literal("list")
                .executes(ServerCommands::list));

        /*
         * The one thing an operator wants that no command had given them: a way to say
         * something to the world they are running.
         */
        commands.register(Commands.literal("say")
                .requires(CommandSource.LEVEL_OWNER)
                .then(Commands.argument("message", ArgumentTypes.GREEDY)
                        .executes(context -> context.server().broadcastChat(
                                context.source().name(),
                                context.get("message", String.class)))));

        commands.register(Commands.literal("tps")
                .executes(ServerCommands::tps));

        commands.register(Commands.literal("seed")
                .executes(context -> context.reply(
                        "Seed: " + context.server().seed())));

        /*
         * Owner-level although it only writes: a save walks every resident chunk, so a
         * player able to ask for one on repeat could stall the tick from the outside.
         */
        commands.register(Commands.literal("save")
                .requires(CommandSource.LEVEL_OWNER)
                .executes(ServerCommands::save));

        commands.register(Commands.literal("stop")
                .requires(CommandSource.LEVEL_OWNER)
                .executes(ServerCommands::stop));

        return commands;
    }

    // ===============================================================
    // The commands
    // ===============================================================

    /**
     * Lists what this source may run, not what exists.
     *
     * <p>Offering a command that answers "you are not allowed to do that" is how a player
     * learns the server has one, which is a worse answer than not mentioning it.
     */
    private static void help(CommandContext context) {
        List<String> names = new ArrayList<>();
        for (CommandNode node : context.commands().visibleTo(context.source())) {
            names.add(node.name());
        }
        context.reply(names.isEmpty()
                ? "You have no commands available."
                : "Commands: " + String.join(", ", names));
    }

    /**
     * What ticks are costing, mean and worst.
     *
     * <p>Both, because they answer different questions: the mean is whether the load is
     * sustainable and the worst is whether something occasional is going wrong, and a
     * server can look fine by one while failing by the other.
     */
    private static void tps(CommandContext context) {
        TickMonitor monitor = context.server().tickMonitor();
        if (monitor.sampled() == 0) {
            context.reply("No ticks measured yet.");
            return;
        }
        context.reply(String.format(
                "TPS %.1f (target %.0f) — mean %.2f ms, worst %.2f ms, budget %.2f ms",
                monitor.ticksPerSecond(), 1000.0 / monitor.budgetMillis(),
                monitor.meanMillis(), monitor.worstMillis(), monitor.budgetMillis()));
    }

    private static void list(CommandContext context) {
        List<ServerPlayerEntity> players = context.server().world().players();
        if (players.isEmpty()) {
            context.reply("Nobody is online.");
            return;
        }
        List<String> names = new ArrayList<>(players.size());
        for (ServerPlayerEntity player : players) {
            names.add(player.getUuid().toString());
        }
        context.reply(players.size() + " online: " + String.join(", ", names));
    }

    private static void save(CommandContext context) {
        Server server = context.server();
        context.reply("Saving '" + server.world().getWorldName() + "'...");
        server.world().save();
        context.reply("Saved.");
    }

    /**
     * Asks the server to stop rather than stopping it here.
     *
     * <p>This runs on whatever thread read the line, and stopping joins the tick thread
     * and then saves. A command that did that itself would be a command that behaves
     * differently depending on who typed it.
     */
    private static void stop(CommandContext context) {
        context.reply("Stopping.");
        context.server().requestStop();
    }
}
