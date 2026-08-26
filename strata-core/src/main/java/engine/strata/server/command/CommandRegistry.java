package engine.strata.server.command;

import engine.strata.server.Server;
import engine.strata.server.command.argument.StringReader;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

// ===============================================================
// CommandRegistry
// ===============================================================

/**
 * Every command, and the walk that turns a typed line into one of them.
 *
 * <p>Held per server rather than statically. The console and the players of one server
 * share a tree; two servers in one process &mdash; which the tests run constantly &mdash;
 * must not.
 */
public final class CommandRegistry {

    /**
     * Longest line accepted.
     *
     * <p>A command from a player is a string from a client, so it is bounded before it is
     * parsed rather than after. Generous against anything a person types and small against
     * anything meant to make the parser work.
     */
    public static final int MAX_LINE_LENGTH = 256;

    private final List<CommandNode> roots = new ArrayList<>();

    public void register(CommandNode root) {
        for (CommandNode existing : roots) {
            if (existing.name().equals(root.name())) {
                throw new IllegalStateException(
                        "'" + root.name() + "' is already registered");
            }
        }
        roots.add(root);
    }

    /** @return the roots this source is allowed to see, in declaration order. */
    public List<CommandNode> visibleTo(CommandSource source) {
        List<CommandNode> visible = new ArrayList<>();
        for (CommandNode root : roots) {
            if (reachableBy(root, source)) {
                visible.add(root);
            }
        }
        return visible;
    }

    // ===============================================================
    // Running
    // ===============================================================

    /**
     * Parses a line and runs what it names.
     *
     * @throws CommandException if it names nothing, will not parse, or is not allowed.
     */
    public void execute(String line, CommandSource source, Server server) {
        if (line == null || line.isBlank()) {
            return;
        }
        if (line.length() > MAX_LINE_LENGTH) {
            throw new CommandException("That command is too long");
        }

        StringReader reader = new StringReader(line.trim());
        CommandContext context = new CommandContext(source, server, this);

        CommandNode matched = walk(roots, reader, context);
        if (matched == null) {
            throw new CommandException("Unknown command. Type 'help'", 0);
        }
        /*
         * Permission is checked on the node that runs rather than on the way in, so a
         * command whose sub-commands differ in level says so per sub-command instead of
         * being gated at its name.
         */
        if (!source.canUse(matched.permissionLevel())) {
            throw new CommandException("You are not allowed to do that");
        }
        if (matched.executor() == null) {
            throw new CommandException("Incomplete command. Expected " + expectedAfter(matched));
        }
        matched.executor().run(context);
    }

    /**
     * Walks as far down the tree as the line goes.
     *
     * <p>Literals are tried before arguments, so a sub-command named {@code all} is not
     * eaten by a word argument beside it. Depth-first with a rewind, because a node that
     * matches its own word may still fail further down and a sibling may not.
     */
    private CommandNode walk(List<CommandNode> candidates, StringReader reader,
                             CommandContext context) {
        reader.skipWhitespace();
        if (!reader.hasMore()) {
            return null;
        }
        for (CommandNode node : ordered(candidates)) {
            int start = reader.cursor();
            if (!node.parse(reader, context)) {
                continue;
            }
            int afterNode = reader.cursor();
            reader.skipWhitespace();
            if (!reader.hasMore()) {
                return node;
            }
            CommandNode deeper = walk(node.children(), reader, context);
            if (deeper != null) {
                return deeper;
            }
            /* This node matched but nothing under it did; the line names something else. */
            reader.cursor(start);
            if (afterNode == start) {
                break;
            }
        }
        return null;
    }

    // ===============================================================
    // Suggesting
    // ===============================================================

    /** @return what the last, possibly partial, word of the line could be completed to. */
    public List<String> suggest(String line, CommandSource source, Server server) {
        String typed = line == null ? "" : line;
        int lastSpace = typed.lastIndexOf(' ');
        String prefix = lastSpace < 0 ? typed : typed.substring(lastSpace + 1);
        String before = lastSpace < 0 ? "" : typed.substring(0, lastSpace);

        CommandContext context = new CommandContext(source, server, this);
        List<CommandNode> candidates = roots;
        if (!before.isBlank()) {
            StringReader reader = new StringReader(before.trim());
            CommandNode node = walk(roots, reader, context);
            if (node == null) {
                return List.of();
            }
            candidates = node.children();
        }

        List<String> suggestions = new ArrayList<>();
        for (CommandNode node : candidates) {
            if (reachableBy(node, source)) {
                suggestions.addAll(node.suggest(context, prefix));
            }
        }
        Collections.sort(suggestions);
        return suggestions;
    }

    // ===============================================================
    // Helpers
    // ===============================================================

    /**
     * Whether a source can reach anything at or under a node.
     *
     * <p>Asked of the whole subtree rather than the node, so a command whose only useful
     * sub-command is out of reach stops being offered, while one that merely has a
     * restricted branch keeps being offered for the branches that are not.
     */
    private static boolean reachableBy(CommandNode node, CommandSource source) {
        if (node.executor() != null && source.canUse(node.permissionLevel())) {
            return true;
        }
        for (CommandNode child : node.children()) {
            if (reachableBy(child, source)) {
                return true;
            }
        }
        return false;
    }

    private static List<CommandNode> ordered(List<CommandNode> nodes) {
        List<CommandNode> literalsFirst = new ArrayList<>(nodes.size());
        for (CommandNode node : nodes) {
            if (node instanceof LiteralNode) {
                literalsFirst.add(node);
            }
        }
        for (CommandNode node : nodes) {
            if (!(node instanceof LiteralNode)) {
                literalsFirst.add(node);
            }
        }
        return literalsFirst;
    }

    private static String expectedAfter(CommandNode node) {
        List<String> options = new ArrayList<>();
        for (CommandNode child : node.children()) {
            options.add(child.usage());
        }
        return options.isEmpty() ? "nothing" : String.join(" or ", options);
    }
}
