package engine.strata.common.network.context;

import engine.strata.common.entity.entities.PlayerEntity;
import engine.strata.common.network.packet.serverbound.PlayerInputSBPacket;
import engine.strata.common.world.ServerWorld;

// ===============================================================
// ServerContext
// ===============================================================

/**
 * What a serverbound packet's handler may do with the connection it arrived on.
 *
 * <p>Capabilities rather than callbacks: a packet that needs only what is already here
 * costs one file and one registration line, and adding one changes nothing that other
 * packets depend on.
 *
 * <p>Only {@code common} types cross this interface. A serverbound packet lives in
 * {@code common} because both sides need to encode and decode it, so a context exposing
 * the server's own classes would make {@code common} depend on {@code server} and take
 * the module split with it.
 */
public interface ServerContext extends PacketContext {

    /** The authoritative world this connection's player is in. */
    ServerWorld world();

    /** The player this connection speaks for, or {@code null} before login completes. */
    PlayerEntity player();

    /** Queues one input to be applied on its own step, in sequence order. */
    void queueInput(PlayerInputSBPacket input);

    /** Asks for a coarse section, to be answered to this connection and no other. */
    void requestLodSection(int level, int x, int y, int z);

    /**
     * Admits this connection to the world at the view distance it asked for.
     *
     * <p>Whether it <em>should</em> be admitted is settled before this is called: the
     * compatibility gate belongs with the packet that carries the claims, not here.
     */
    void acceptLogin(int viewDistanceChunks, boolean lodAligned);

    /**
     * Takes a line this player typed, which the server classifies as a command or as
     * something said. The client does not get to decide which.
     */
    void say(String line);

    /** Ends the connection, telling the far end why while it can still be told. */
    void disconnect(String reason);
}
