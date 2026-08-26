package engine.strata.common.network.packet.clientbound;

import engine.strata.api.data.DataCodec;
import engine.strata.api.registry.Identifier;
import engine.strata.common.network.ConnectionState;
import engine.strata.common.network.context.ClientContext;
import engine.strata.common.network.packet.Packet;
import engine.strata.common.network.packet.PacketSpec;

// ===============================================================
// AddPlayerCBPacket
// ===============================================================

/**
 * Somebody else has come into view, and here is where they are.
 *
 * <p>The first packet in the table to carry an entity. It says only that one exists and
 * where it starts; everything after this arrives as
 * {@link PlayerMovedCBPacket}, and the pairing is deliberate — a client that
 * received positions for a player it was never told about would have to decide whether
 * to invent one, and inventing entities from movement is how a mirror ends up holding
 * things the authority does not.
 *
 * <p>Sent again if the same player leaves view and returns. That is not a duplicate:
 * a {@link RemovePlayerCBPacket} went in between, and the client genuinely has
 * nothing by then.
 *
 * <h2>Why the id is the server's entity id</h2>
 *
 * <p>It is unique within the process that assigned it, which is the only process that
 * assigns any, and it is what the removal packet has to name. A UUID would be stabler
 * across sessions and is what identity will eventually want, but identity is absent
 * this phase on purpose and half of it now would be worse than none.
 *
 * @param entityId the server's id for this player, and what removal will name.
 * @param x        world X the player is at.
 * @param y        world Y the player is at.
 * @param z        world Z the player is at.
 * @param yaw      where they are looking, in degrees.
 * @param pitch    how far up or down they are looking, in degrees.
 */
public record AddPlayerCBPacket(
        int entityId, double x, double y, double z, float yaw, float pitch)
        implements Packet<ClientContext> {

    public static final DataCodec<AddPlayerCBPacket> CODEC = DataCodec.of(
            (packet, target) -> target
                    .putInt("e", packet.entityId())
                    .putDouble("x", packet.x())
                    .putDouble("y", packet.y())
                    .putDouble("z", packet.z())
                    .putFloat("a", packet.yaw())
                    .putFloat("p", packet.pitch()),
            source -> new AddPlayerCBPacket(
                    source.getInt("e"),
                    source.getDouble("x"), source.getDouble("y"), source.getDouble("z"),
                    source.getFloat("a"), source.getFloat("p")));

    public static final PacketSpec<AddPlayerCBPacket, ClientContext> SPEC = PacketSpec
            .clientbound(Identifier.ofEngine("add_player"), ConnectionState.PLAY, CODEC)
            .handler((packet, context) -> context.players().spawn(packet.entityId(),
                    packet.x(), packet.y(), packet.z(), packet.yaw(), packet.pitch()));

    @Override
    public PacketSpec<?, ?> spec() {
        return SPEC;
    }
}
