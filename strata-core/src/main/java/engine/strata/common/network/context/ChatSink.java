package engine.strata.common.network.context;

// ===============================================================
// ChatSink
// ===============================================================

/**
 * Where a line of text goes once it reaches a client.
 *
 * <p>Declared here for the reason every client sink is: the thing that draws chat lives
 * under {@code client}, and {@code common} may not name it.
 */
public interface ChatSink {

    /** Somebody said something, under the name the server chose for them. */
    void said(String sender, String text);

    /** The server said something to this client alone. */
    void system(String text);
}
