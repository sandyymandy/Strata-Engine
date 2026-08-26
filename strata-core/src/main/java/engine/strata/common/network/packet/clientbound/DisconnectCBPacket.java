package engine.strata.common.network.packet.clientbound;

import engine.strata.api.data.DataCodec;
import engine.strata.api.registry.Identifier;
import engine.strata.common.network.ConnectionState;
import engine.strata.common.network.context.ClientContext;
import engine.strata.common.network.packet.Packet;
import engine.strata.common.network.packet.PacketSpec;

// ===============================================================
// DisconnectCBPacket
// ===============================================================

/**
 * Why the connection is over, said before it is.
 *
 * <p>It exists at login rather than being left for later because the most common
 * failure a connection has is two builds that do not agree, and the worst version of it
 * is a client that hangs with no explanation while the server has already decided. A
 * reason a player can read turns "it didn't work" into "update your game".
 *
 * <p>Advisory, and known to be: a socket can drop without this ever arriving, so nothing
 * may depend on having received one. It is the difference between a disconnect that
 * explains itself and one that does not, not a guarantee.
 *
 * @param reason a short sentence meant for a person.
 */
public record DisconnectCBPacket(String reason) implements Packet<ClientContext> {

    public static final DataCodec<DisconnectCBPacket> CODEC = DataCodec.of(
            (packet, target) -> target.putString("r", packet.reason()),
            source -> new DisconnectCBPacket(source.getString("r")));

    public static final PacketSpec<DisconnectCBPacket, ClientContext> SPEC = PacketSpec
            .clientbound(Identifier.ofEngine("disconnect"), ConnectionState.LOGIN, CODEC)
            .handler((packet, context) -> context.refused(packet.reason()));

    @Override
    public PacketSpec<?, ?> spec() {
        return SPEC;
    }
}
