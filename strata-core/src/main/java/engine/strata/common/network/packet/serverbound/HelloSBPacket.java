package engine.strata.common.network.packet.serverbound;

import engine.strata.api.data.DataCodec;
import engine.strata.api.registry.Identifier;
import engine.strata.common.network.ConnectionState;
import engine.strata.common.network.context.ServerContext;
import engine.strata.common.network.packet.Packet;
import engine.strata.common.network.packet.PacketRegistry;
import engine.strata.common.network.packet.PacketSpec;
import engine.strata.common.network.packet.Packets;

// ===============================================================
// HelloSBPacket
// ===============================================================

/**
 * The first thing a client says: which protocol it speaks, and how much world it wants.
 *
 * <p>Sent once, in {@link engine.strata.common.network.ConnectionState#LOGIN}, before
 * anything exists on either side that could disagree about a packet shape. The version
 * is first because it is the check that makes every later check meaningful: two builds
 * that disagree about what an id means cannot usefully compare anything else.
 *
 * <h2>Why the view distance travels here</h2>
 *
 * <p>It decides how much terrain the server keeps loaded and streams, so the server
 * cannot start doing either until it knows. It used to arrive as a method call from the
 * client object into the server object &mdash; possible only because they share a
 * process, and exactly the kind of shortcut the split exists to remove. A server should
 * learn what a client wants by being told over the connection, the same way from a
 * client in the same process as from one across the world.
 *
 * <h2>Why the packet table travels here</h2>
 *
 * <p>Wire ids are handed out in sorted identifier order, so two builds that agree about
 * the protocol version and hold a <em>different set</em> of packets — a plugin on one end
 * and not the other — renumber from the first identifier they differ at, and every id
 * after it quietly means something else. The version check cannot see that. The
 * fingerprint can, and turns a desync that presents as garbage fields into a refusal that
 * names itself.
 *
 * <p>There is deliberately no name and no account here. Who a player <em>is</em> belongs
 * with hosting and authentication, and half-designing it now would be worse than not
 * having it.
 *
 * @param packetTable {@link PacketRegistry#fingerprint()} of the sending build.
 */
public record HelloSBPacket(int protocolVersion, int viewDistanceChunks, boolean lodAligned,
                               long packetTable)
        implements Packet<ServerContext> {

    public static final DataCodec<HelloSBPacket> CODEC = DataCodec.of(
            (packet, target) -> target
                    .putInt("v", packet.protocolVersion())
                    .putInt("d", packet.viewDistanceChunks())
                    .putBoolean("a", packet.lodAligned())
                    .putLong("t", packet.packetTable()),
            source -> new HelloSBPacket(
                    source.getInt("v"),
                    source.getInt("d"),
                    source.getBoolean("a"),
                    source.getLong("t")));

    /** This build's hello: its own protocol version and its own table. */
    public static HelloSBPacket of(int viewDistanceChunks, boolean lodAligned) {
        return new HelloSBPacket(Packets.PROTOCOL_VERSION, viewDistanceChunks, lodAligned,
                PacketRegistry.fingerprint());
    }

    public static final PacketSpec<HelloSBPacket, ServerContext> SPEC = PacketSpec
            .serverbound(Identifier.ofEngine("hello"), ConnectionState.LOGIN, CODEC)
            .handler(HelloSBPacket::checkAndAdmit);

    /**
     * The compatibility gate, in the order that makes each check meaningful: builds that
     * disagree about what an id means cannot usefully compare anything else, and builds
     * holding different packets would read every later id as the wrong one.
     */
    private static void checkAndAdmit(HelloSBPacket packet, ServerContext context) {
        if (packet.protocolVersion() != Packets.PROTOCOL_VERSION) {
            context.disconnect("This server speaks protocol " + Packets.PROTOCOL_VERSION
                    + " and your client speaks " + packet.protocolVersion()
                    + ". One of you needs updating.");
            return;
        }
        if (packet.packetTable() != PacketRegistry.fingerprint()) {
            context.disconnect("This server and your client have different packet tables, so the two"
                    + " builds would read each other's packets as the wrong ones. They"
                    + " are usually different plugins or a different engine build.");
            return;
        }
        context.acceptLogin(packet.viewDistanceChunks(), packet.lodAligned());
    }

    @Override
    public PacketSpec<?, ?> spec() {
        return SPEC;
    }
}
