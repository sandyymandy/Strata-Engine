package engine.strata.server.command;

// ===============================================================
// CommandException
// ===============================================================

/**
 * A command that could not be parsed or could not be run, with the reason a person reads.
 *
 * <p>Carries where in the line it went wrong, because "unknown command" for a typo in the
 * third argument is the error message equivalent of a silent failure.
 */
public final class CommandException extends RuntimeException {

    /** Position in the line the failure was at, or {@code -1} when it was not positional. */
    private final int cursor;

    public CommandException(String message) {
        this(message, -1);
    }

    public CommandException(String message, int cursor) {
        super(message);
        this.cursor = cursor;
    }

    public int cursor() {
        return cursor;
    }

    /** @return the message with the position marked, when there is one to mark. */
    public String describe(String line) {
        if (cursor < 0 || cursor > line.length()) {
            return getMessage();
        }
        return getMessage() + " at position " + cursor + ": '"
                + line.substring(0, Math.min(cursor, line.length())) + "<--[here]";
    }
}
