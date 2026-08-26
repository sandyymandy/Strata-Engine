package engine.strata.common.network;

// ===============================================================
// PacketFlow
// ===============================================================

/**
 * Which way a packet travels.
 *
 * <p>A packet type belongs to exactly one direction, and a connection only accepts
 * the one it is supposed to receive. That is not politeness: it is what stops a
 * client from sending itself the packets that decide game rules, by sending the
 * server a packet the server only ever <em>writes</em>.
 */
public enum PacketFlow {

    /** Client to server: an intent, never a fact. */
    SERVER_BOUND,

    /** Server to client: the authoritative answer. */
    CLIENT_BOUND;

    /** @return the direction a side receiving this one sends in. */
    public PacketFlow opposite() {
        return this == SERVER_BOUND ? CLIENT_BOUND : SERVER_BOUND;
    }
}
