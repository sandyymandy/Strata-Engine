package engine.strata.common.network.packet.clientbound;

import engine.strata.api.data.DataCodec;
import engine.strata.api.registry.Identifier;
import engine.strata.common.network.ConnectionState;
import engine.strata.common.network.context.ClientContext;
import engine.strata.common.network.packet.Packet;
import engine.strata.common.network.packet.PacketSpec;

// ===============================================================
// ChatMessageCBPacket
// ===============================================================

/**
 * Somebody said something.
 *
 * <p>Separate from {@link SystemMessageCBPacket} rather than being one packet with the
 * sender left empty: this is attributable and will want per-sender treatment eventually,
 * that one is the server addressing a person. Widening one packet to answer two questions
 * has already cost this phase more than once.
 *
 * <p>The name is what the server decided to call them, not an id the client resolves.
 * Players have only a uuid until identity lands, and where that becomes a name is the
 * server's business alone.
 *
 * @param sender the display name the server chose.
 * @param text   what they said, already stripped of anything that could forge a line.
 */
public record ChatMessageCBPacket(String sender, String text)
        implements Packet<ClientContext> {

    public static final DataCodec<ChatMessageCBPacket> CODEC = DataCodec.of(
            (packet, target) -> target
                    .putString("s", packet.sender())
                    .putString("t", packet.text()),
            source -> new ChatMessageCBPacket(source.getString("s"), source.getString("t")));

    public static final PacketSpec<ChatMessageCBPacket, ClientContext> SPEC = PacketSpec
            .clientbound(Identifier.ofEngine("chat_message"), ConnectionState.PLAY, CODEC)
            .handler((packet, context) -> context.chat().said(packet.sender(), packet.text()));

    @Override
    public PacketSpec<?, ?> spec() {
        return SPEC;
    }
}
