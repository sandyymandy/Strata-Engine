package engine.strata.server.command.argument;

import engine.strata.api.registry.Identifier;
import engine.strata.common.registries.Registries;
import engine.strata.server.command.CommandContext;
import engine.strata.server.command.CommandException;
import engine.strata.server.network.ServerPlayerEntity;

import java.util.ArrayList;
import java.util.List;

// ===============================================================
// ArgumentTypes
// ===============================================================

/**
 * The argument types the engine ships, registered like any other content.
 *
 * <p>A registry rather than an enum because of {@link #PLAYER}: it resolves against the
 * world rather than against the text, and the next type somebody wants will resolve
 * against something this package has never heard of.
 */
public final class ArgumentTypes {

    /** A whole number. */
    public static final ArgumentType<Integer> INTEGER = register("integer", (reader, context) -> {
        String word = reader.readWord();
        try {
            return Integer.valueOf(word);
        } catch (NumberFormatException notANumber) {
            throw new CommandException("Expected a whole number", reader.cursor() - word.length());
        }
    });

    /** A number, whole or not. */
    public static final ArgumentType<Double> DOUBLE = register("double", (reader, context) -> {
        String word = reader.readWord();
        try {
            return Double.valueOf(word);
        } catch (NumberFormatException notANumber) {
            throw new CommandException("Expected a number", reader.cursor() - word.length());
        }
    });

    /** One space-delimited word. */
    public static final ArgumentType<String> WORD = register("word", (reader, context) -> {
        String word = reader.readWord();
        if (word.isEmpty()) {
            throw new CommandException("Expected a word", reader.cursor());
        }
        return word;
    });

    /** Everything left, spaces included. Only ever the last argument of a command. */
    public static final ArgumentType<String> GREEDY = register("greedy", (reader, context) -> {
        String rest = reader.readRemaining();
        if (rest.isEmpty()) {
            throw new CommandException("Expected some text", reader.cursor());
        }
        return rest;
    });

    /** A player who is online, by name, resolved against the world rather than trusted. */
    public static final ArgumentType<ServerPlayerEntity> PLAYER =
            register("player", new ArgumentType<>() {

                @Override
                public ServerPlayerEntity parse(StringReader reader, CommandContext context) {
                    int start = reader.cursor();
                    String word = reader.readWord();
                    for (ServerPlayerEntity player : online(context)) {
                        if (player.getUuid().toString().equals(word)) {
                            return player;
                        }
                    }
                    throw new CommandException("No player named '" + word + "' is online", start);
                }

                @Override
                public List<String> suggest(CommandContext context, String partial) {
                    List<String> names = new ArrayList<>();
                    for (ServerPlayerEntity player : online(context)) {
                        String name = player.getUuid().toString();
                        if (name.startsWith(partial)) {
                            names.add(name);
                        }
                    }
                    return names;
                }
            });

    private ArgumentTypes() {
    }

    /**
     * Players are named by uuid until identity gives them a name, so that is what the
     * argument matches. When it does, this is the one place that changes.
     */
    private static List<ServerPlayerEntity> online(CommandContext context) {
        return context.hasServer() ? context.server().world().players() : List.of();
    }

    private static <T> ArgumentType<T> register(String path, ArgumentType<T> type) {
        return Registries.COMMAND_ARGUMENT.register(Identifier.ofEngine(path), type);
    }

    /** Loads this class, and with it every registration above. */
    public static void touch() {
    }
}
