package engine.strata.common.network.packet.clientbound;

import engine.strata.api.data.DataCodec;
import engine.strata.api.registry.Identifier;
import engine.strata.common.network.ConnectionState;
import engine.strata.common.network.context.ClientContext;
import engine.strata.common.network.packet.Packet;
import engine.strata.common.network.packet.PacketSpec;

// ===============================================================
// SystemMessageCBPacket
// ===============================================================

/**
 * The server talking to one person: command output, a refusal, or a notice.
 *
 * <p>Not attributed, because nobody said it.
 */
public record SystemMessageCBPacket(String text) implements Packet<ClientContext> {

    public static final DataCodec<SystemMessageCBPacket> CODEC = DataCodec.of(
            (packet, target) -> target.putString("t", packet.text()),
            source -> new SystemMessageCBPacket(source.getString("t")));

    public static final PacketSpec<SystemMessageCBPacket, ClientContext> SPEC = PacketSpec
            .clientbound(Identifier.ofEngine("system_message"), ConnectionState.PLAY, CODEC)
            .handler((packet, context) -> context.chat().system(packet.text()));

    @Override
    public PacketSpec<?, ?> spec() {
        return SPEC;
    }
}
