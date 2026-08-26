package engine.strata.common.network.packet.clientbound;

import engine.strata.api.data.DataCodec;
import engine.strata.api.registry.Identifier;
import engine.strata.common.network.ConnectionState;
import engine.strata.common.network.context.ClientContext;
import engine.strata.common.network.packet.Packet;
import engine.strata.common.network.packet.PacketSpec;

// ===============================================================
// RemovePlayerCBPacket
// ===============================================================

/**
 * Somebody else is no longer this client's concern.
 *
 * <p>Covers both ways that happens — they walked out of view, or they left the server —
 * and deliberately does not distinguish them. A client does the same thing either way,
 * and a reason it cannot act on is a field that exists to be ignored.
 *
 * <p>An id this client does not hold is not an error. A removal can follow a player out
 * of view that a lossy moment never delivered a spawn for, and dropping it quietly is
 * the only behaviour that leaves the two sides agreeing.
 *
 * @param entityId the player to forget, as named by {@link AddPlayerCBPacket}.
 */
public record RemovePlayerCBPacket(int entityId)
        implements Packet<ClientContext> {

    public static final DataCodec<RemovePlayerCBPacket> CODEC = DataCodec.of(
            (packet, target) -> target.putInt("e", packet.entityId()),
            source -> new RemovePlayerCBPacket(source.getInt("e")));

    public static final PacketSpec<RemovePlayerCBPacket, ClientContext> SPEC = PacketSpec
            .clientbound(Identifier.ofEngine("remove_player"), ConnectionState.PLAY, CODEC)
            .handler((packet, context) -> context.players().remove(packet.entityId()));

    @Override
    public PacketSpec<?, ?> spec() {
        return SPEC;
    }
}
