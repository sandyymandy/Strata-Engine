package engine.strata.server.command.argument;

// ===============================================================
// StringReader
// ===============================================================

/**
 * A cursor over a command line.
 *
 * <p>A cursor rather than a split on spaces, for two reasons that both show up
 * immediately: a greedy argument has to take the rest of the line including its spaces,
 * and an error is only useful if it can say <em>where</em>. Splitting first throws away
 * both.
 */
public final class StringReader {

    private final String line;
    private int cursor;

    public StringReader(String line) {
        this.line = line;
    }

    public String line() {
        return line;
    }

    public int cursor() {
        return cursor;
    }

    public void cursor(int cursor) {
        this.cursor = cursor;
    }

    public boolean hasMore() {
        return cursor < line.length();
    }

    public char peek() {
        return line.charAt(cursor);
    }

    public void skipWhitespace() {
        while (hasMore() && line.charAt(cursor) == ' ') {
            cursor++;
        }
    }

    /** Reads up to the next space. Empty when the cursor is already at one or at the end. */
    public String readWord() {
        int start = cursor;
        while (hasMore() && line.charAt(cursor) != ' ') {
            cursor++;
        }
        return line.substring(start, cursor);
    }

    /** Reads everything left, spaces included. */
    public String readRemaining() {
        String rest = line.substring(cursor);
        cursor = line.length();
        return rest;
    }
}
