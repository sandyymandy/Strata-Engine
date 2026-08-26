package engine.strata.server.command;

import engine.strata.common.testsupport.TestRegistries;
import engine.strata.server.command.argument.ArgumentTypes;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// CommandRegistryTest
// ===============================================================

/**
 * The tree, without a server behind it.
 *
 * <p>That it can be tested this way is most of the reason it is a tree: parsing,
 * permission and suggestion are decisions about the line and the source, and none of them
 * needs a world to be wrong.
 */
final class CommandRegistryTest {

    /** Argument types are registry content, so the backing store has to exist first. */
    @BeforeAll
    static void installRegistries() {
        TestRegistries.install();
    }

    private CommandRegistry commands;
    private final List<String> output = new ArrayList<>();

    @BeforeEach
    void buildATree() {
        commands = new CommandRegistry();
        output.clear();

        commands.register(Commands.literal("help")
                .executes(context -> context.reply("helped")));

        commands.register(Commands.literal("stop")
                .requires(CommandSource.LEVEL_OWNER)
                .executes(context -> context.reply("stopping")));

        commands.register(Commands.literal("say")
                .then(Commands.argument("message", ArgumentTypes.GREEDY)
                        .executes(context -> context.reply(
                                "said " + context.get("message", String.class)))));

        commands.register(Commands.literal("view")
                .then(Commands.literal("all")
                        .executes(context -> context.reply("all")))
                .then(Commands.argument("distance", ArgumentTypes.INTEGER)
                        .executes(context -> context.reply(
                                "distance " + context.get("distance", Integer.class)))));
    }

    // ===============================================================
    // Parsing
    // ===============================================================

    @Test
    void aBareCommandRuns() {
        run("help", owner());
        assertEquals(List.of("helped"), output);
    }

    @Test
    void anArgumentReachesTheCommandParsed() {
        run("view 12", owner());
        assertEquals(List.of("distance 12"), output);
    }

    /** Greedy takes the spaces with it, which is the whole reason a cursor is used. */
    @Test
    void aGreedyArgumentTakesTheRestOfTheLine() {
        run("say hello there world", owner());
        assertEquals(List.of("said hello there world"), output);
    }

    /**
     * A sub-command beside an argument that would also match it. Literals are tried first,
     * so {@code all} stays a sub-command rather than being eaten as a number that failed.
     */
    @Test
    void aLiteralWinsAgainstAnArgumentBesideIt() {
        run("view all", owner());
        assertEquals(List.of("all"), output);
    }

    @Test
    void anUnknownCommandSaysSo() {
        CommandException refused = assertThrows(CommandException.class, () -> run("nope", owner()));
        assertTrue(refused.getMessage().contains("Unknown command"));
    }

    @Test
    void aCommandMissingItsArgumentNamesWhatItWanted() {
        CommandException refused = assertThrows(CommandException.class, () -> run("say", owner()));
        assertTrue(refused.getMessage().contains("<message>"),
                "the error should name what was expected: " + refused.getMessage());
    }

    @Test
    void anArgumentOfTheWrongShapeIsNotAMatch() {
        assertThrows(CommandException.class, () -> run("view sideways", owner()));
    }

    @Test
    void aBlankLineIsNotAnError() {
        run("   ", owner());
        assertTrue(output.isEmpty());
    }

    @Test
    void anOverlongLineIsRefusedBeforeItIsParsed() {
        String tooLong = "say " + "x".repeat(CommandRegistry.MAX_LINE_LENGTH);
        assertThrows(CommandException.class, () -> run(tooLong, owner()));
    }

    // ===============================================================
    // Permission
    // ===============================================================

    @Test
    void aSourceBelowTheRequiredLevelIsRefused() {
        CommandException refused = assertThrows(CommandException.class, () -> run("stop", player()));
        assertTrue(refused.getMessage().contains("not allowed"));
        assertTrue(output.isEmpty(), "a refused command must not have run");
    }

    @Test
    void theSameCommandRunsForASourceThatMayUseIt() {
        run("stop", owner());
        assertEquals(List.of("stopping"), output);
    }

    @Test
    void whatIsVisibleFollowsWhatIsAllowed() {
        List<String> forPlayer = names(commands.visibleTo(player()));
        List<String> forOwner = names(commands.visibleTo(owner()));

        assertTrue(forPlayer.contains("help"));
        assertTrue(forOwner.contains("stop"));
        assertTrue(!forPlayer.contains("stop"),
                "a command a player cannot run should not be offered to them");
    }

    // ===============================================================
    // Suggestions
    // ===============================================================

    @Test
    void aPartialNameSuggestsTheCommandsItCouldBe() {
        assertEquals(List.of("say", "stop"), commands.suggest("s", owner()  , null));
    }

    @Test
    void suggestionsRespectPermission() {
        assertEquals(List.of("say"), commands.suggest("s", player(), null),
                "a command out of reach should not be suggested");
    }

    @Test
    void subCommandsAreSuggestedAfterTheirParent() {
        assertEquals(List.of("all"), commands.suggest("view a", owner(), null));
    }

    // ===============================================================
    // Helpers
    // ===============================================================

    private void run(String line, CommandSource source) {
        commands.execute(line, source, null);
    }

    private static List<String> names(List<CommandNode> nodes) {
        List<String> names = new ArrayList<>();
        for (CommandNode node : nodes) {
            names.add(node.name());
        }
        return names;
    }

    private CommandSource owner() {
        return new TestSource(CommandSource.LEVEL_OWNER);
    }

    private CommandSource player() {
        return new TestSource(CommandSource.LEVEL_ALL);
    }

    private final class TestSource implements CommandSource {

        private final int level;

        private TestSource(int level) {
            this.level = level;
        }

        @Override
        public int permissionLevel() {
            return level;
        }

        @Override
        public String name() {
            return "test";
        }

        @Override
        public void sendMessage(String message) {
            output.add(message);
        }
    }
}
