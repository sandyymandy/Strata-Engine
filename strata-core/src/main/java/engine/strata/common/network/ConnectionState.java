package engine.strata.common.network;

// ===============================================================
// ConnectionState
// ===============================================================

/**
 * How far along a connection is, and therefore which packets are meaningful on it.
 *
 * <p>The same numeric id means different things in different states, which is what
 * keeps the id space small, but the reason the states exist is narrower than that: a
 * connection that has not finished identifying itself must not be able to reach the
 * packets that move a player or edit the world. Anything arriving outside the state
 * it was registered for is refused rather than interpreted.
 */
public enum ConnectionState {

    /** Freshly opened. Protocol version and registry agreement are settled here. */
    HANDSHAKE,

    /** Identifying the player. Nothing here touches the world. */
    LOGIN,

    /** In the world. Everything that simulates or draws travels in this state. */
    PLAY
}
