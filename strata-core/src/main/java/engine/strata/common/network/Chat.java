package engine.strata.common.network;

// ===============================================================
// Chat
// ===============================================================

/**
 * What a line of text is allowed to be before anyone is shown it.
 *
 * <p>Shared by both sides on purpose. The server enforces it because a client is not to be
 * trusted; a client applies it to its own outgoing line so that what it typed is what it
 * sees sent, rather than discovering the difference by being cut off.
 */
public final class Chat {

    /**
     * Longest line accepted.
     *
     * <p>Generous against anything a person types, and bounded because a chat line is the
     * cheapest thing a client can send and the most expensive thing a server can be made
     * to broadcast.
     */
    public static final int MAX_LENGTH = 256;

    private Chat() {
    }

    /**
     * Strips what could forge a line, and trims the rest to length.
     *
     * <p>Control characters are the point, and length is the easy half. A client sending
     * {@code "hello\n<Somebody> I never said this"} would otherwise put a line in every
     * other player's chat attributed to a player who did not type it, because a renderer
     * draws what it is given and a newline is a line break.
     *
     * @return the line as it may be shown, which is empty when nothing usable was left.
     */
    public static String sanitise(String line) {
        if (line == null) {
            return "";
        }
        StringBuilder clean = new StringBuilder(Math.min(line.length(), MAX_LENGTH));
        for (int i = 0; i < line.length() && clean.length() < MAX_LENGTH; i++) {
            char c = line.charAt(i);
            /*
             * Space is the one character below 0x20 worth keeping, and the section sign is
             * excluded because it is the formatting escape everywhere this kind of engine
             * has one — reserving it now costs nothing and taking it back later costs a
             * protocol change.
             */
            if (c >= ' ' && c != '\u007F' && c != '\u00A7') {
                clean.append(c);
            }
        }
        return clean.toString().trim();
    }
}
