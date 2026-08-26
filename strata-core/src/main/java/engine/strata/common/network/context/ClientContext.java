package engine.strata.common.network.context;

import engine.strata.common.network.packet.clientbound.LoginSuccessCBPacket;
import engine.strata.common.network.packet.clientbound.PlayerPositionCBPacket;

// ===============================================================
// ClientContext
// ===============================================================

/**
 * What a clientbound packet's handler may do with what it was told.
 *
 * <p>Nothing here decides anything. Every arrival has already been settled by the only
 * side entitled to settle it, and a client that second-guessed one would only be
 * arranging to disagree.
 *
 * <p>The rule that shapes this is stricter than on the server's side: coarse terrain and
 * the remote players are the view's, and {@code common} may not name
 * {@code client.render} at all. So what the view has to do arrives through
 * {@link LodSink} and {@link RemotePlayers}, which are declared on this side of the line
 * and implemented over there.
 *
 * <p>Two implementations exist, and login is the reason. A client has no world until the
 * server says so, so the login phase supplies a context that answers only
 * {@link #joined} and {@link #refused}, and play swaps in one that can do the rest.
 */
public interface ClientContext extends PacketContext {

    /** The mirror arrivals are applied to, or {@code null} during login. */
    WorldSink world();

    LodSink lod();

    /** Where chat and system messages are shown. */
    ChatSink chat();

    RemotePlayers players();

    /**
     * The authoritative state of this client's own player.
     *
     * <p>The one arrival that is not simply applied: prediction compares it against what
     * this side believed at that sequence and, most of the time, does nothing with it.
     * An answer that agrees is not news, and applying it anyway would be a discontinuity
     * for its own sake.
     */
    void correctLocalPlayer(PlayerPositionCBPacket packet);

    void joined(LoginSuccessCBPacket packet);

    /** Advisory: a link can drop without one ever arriving. */
    void refused(String reason);
}
