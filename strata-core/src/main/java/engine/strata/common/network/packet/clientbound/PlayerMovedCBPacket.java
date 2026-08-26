package engine.strata.common.network.packet.clientbound;

import engine.strata.api.data.DataCodec;
import engine.strata.api.registry.Identifier;
import engine.strata.common.network.ConnectionState;
import engine.strata.common.network.context.ClientContext;
import engine.strata.common.network.packet.Packet;
import engine.strata.common.network.packet.PacketSpec;

// ===============================================================
// PlayerMovedCBPacket
// ===============================================================

/**
 * Where somebody else is now.
 *
 * <p>Sent every tick for every player a session has announced, and applied outright:
 * a remote player is told, never predicted, so there is nothing here to reconcile
 * against and nothing this side could have run early.
 *
 * <h2>Why this is not {@link PlayerPositionCBPacket}</h2>
 *
 * <p>That packet answers a run of the receiving player's own inputs, and everything on
 * it beyond the position exists for reconciliation: the solver's real momentum, the
 * ground contact, and the sequence that says which inputs it accounts for. A client
 * rewinds to that state rather than teleporting to a coordinate. None of it means
 * anything for a player this side never predicted, and widening one packet to answer
 * both questions is how a field ends up correct for one caller and quietly wrong for
 * the other.
 *
 * <p>The ground flag is here even so, because it is not momentum: it is what a body
 * is resting on, and a collision box drawn for a player the solver never steps has no
 * other way to know.
 *
 * @param entityId the player this describes, as named by {@link AddPlayerCBPacket}.
 * @param x        world X the player is at.
 * @param y        world Y the player is at.
 * @param z        world Z the player is at.
 * @param yaw      where they are looking, in degrees.
 * @param pitch    how far up or down they are looking, in degrees.
 * @param onGround whether the server had them resting on a surface.
 */
public record PlayerMovedCBPacket(
        int entityId, double x, double y, double z,
        float yaw, float pitch, boolean onGround)
        implements Packet<ClientContext> {

    public static final DataCodec<PlayerMovedCBPacket> CODEC = DataCodec.of(
            (packet, target) -> target
                    .putInt("e", packet.entityId())
                    .putDouble("x", packet.x())
                    .putDouble("y", packet.y())
                    .putDouble("z", packet.z())
                    .putFloat("a", packet.yaw())
                    .putFloat("p", packet.pitch())
                    .putBoolean("g", packet.onGround()),
            source -> new PlayerMovedCBPacket(
                    source.getInt("e"),
                    source.getDouble("x"), source.getDouble("y"), source.getDouble("z"),
                    source.getFloat("a"), source.getFloat("p"),
                    source.getBoolean("g")));

    public static final PacketSpec<PlayerMovedCBPacket, ClientContext> SPEC = PacketSpec
            .clientbound(Identifier.ofEngine("player_moved"), ConnectionState.PLAY, CODEC)
            .handler((packet, context) -> context.players().move(packet.entityId(),
                    packet.x(), packet.y(), packet.z(), packet.yaw(), packet.pitch(),
                    packet.onGround()));

    @Override
    public PacketSpec<?, ?> spec() {
        return SPEC;
    }
}
