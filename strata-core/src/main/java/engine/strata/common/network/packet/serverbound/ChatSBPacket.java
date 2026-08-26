package engine.strata.common.network.packet.serverbound;

import engine.strata.api.data.DataCodec;
import engine.strata.api.registry.Identifier;
import engine.strata.common.network.ConnectionState;
import engine.strata.common.network.context.ServerContext;
import engine.strata.common.network.packet.Packet;
import engine.strata.common.network.packet.PacketSpec;

// ===============================================================
// ChatSBPacket
// ===============================================================

/**
 * A line the player typed, whatever it turns out to be.
 *
 * <p>A line beginning with {@code /} is a command and anything else is something said, and
 * <strong>the server decides which</strong>. A client that classified would be a client
 * deciding whether what it sent is subject to a permission check, which is the first thing
 * a modified one would lie about.
 *
 * @param line exactly what was typed, untrusted and unbounded until the server says so.
 */
public record ChatSBPacket(String line) implements Packet<ServerContext> {

    public static final DataCodec<ChatSBPacket> CODEC = DataCodec.of(
            (packet, target) -> target.putString("l", packet.line()),
            source -> new ChatSBPacket(source.getString("l")));

    public static final PacketSpec<ChatSBPacket, ServerContext> SPEC = PacketSpec
            .serverbound(Identifier.ofEngine("chat"), ConnectionState.PLAY, CODEC)
            .handler((packet, context) -> context.say(packet.line()));

    @Override
    public PacketSpec<?, ?> spec() {
        return SPEC;
    }
}
