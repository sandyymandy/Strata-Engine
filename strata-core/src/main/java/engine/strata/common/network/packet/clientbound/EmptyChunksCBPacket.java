package engine.strata.common.network.packet.clientbound;

import engine.strata.api.data.DataCodec;
import engine.strata.api.registry.Identifier;
import engine.strata.common.network.ConnectionState;
import engine.strata.common.network.context.ClientContext;
import engine.strata.common.network.packet.Packet;
import engine.strata.common.network.packet.PacketSpec;
import engine.strata.common.world.chunk.ChunkPos;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

// ===============================================================
// EmptyChunksCBPacket
// ===============================================================

/**
 * Chunk positions that hold nothing but air.
 *
 * <p>Sending nothing would be cheaper and is wrong. "There is nothing here" and
 * "nothing has arrived here yet" look identical to a client that is told neither, and
 * they are not the same: the first means a volume is complete, and the second means it
 * is still filling in. A renderer that cannot tell them apart has to assume the
 * pessimistic one, and everything around a hole it cannot rule out stays hidden.
 *
 * <p>That is not hypothetical. Most of a 3D world above the surface is air, so without
 * this packet the sky is a permanent gap in the client's picture of what it has, and the
 * terrain underneath it never draws.
 *
 * <p><strong>Many per packet, and not necessarily adjacent.</strong> One position per
 * packet meant a session that flew for a minute sent thirty thousand of them against
 * sixteen hundred carrying terrain. Vertical runs were tried first and barely helped:
 * air is discovered as the generator works outward, so when a position is ready to send,
 * the rest of its column usually does not exist yet and the run is length one. A batch
 * carries whatever is pending regardless of where it sits, which is the one grouping that
 * does not depend on the order terrain happens to generate in.
 *
 * @param positions packed chunk positions, each as {@code ChunkPos.pack}.
 */
public record EmptyChunksCBPacket(List<Long> positions)
        implements Packet<ClientContext> {

    /** Bytes per position: one packed long. */
    private static final int BYTES_PER_POSITION = Long.BYTES;

    public static final DataCodec<EmptyChunksCBPacket> CODEC = DataCodec.of(
            (packet, target) -> {
                ByteBuffer buffer = ByteBuffer.allocate(
                        packet.positions().size() * BYTES_PER_POSITION);
                for (long packed : packet.positions()) {
                    buffer.putLong(packed);
                }
                target.putBytes("positions", buffer.array());
            },
            source -> {
                ByteBuffer buffer = ByteBuffer.wrap(source.getBytes("positions"));
                List<Long> positions = new ArrayList<>(buffer.remaining() / BYTES_PER_POSITION);
                while (buffer.remaining() >= BYTES_PER_POSITION) {
                    positions.add(buffer.getLong());
                }
                return new EmptyChunksCBPacket(List.copyOf(positions));
            });

    public static final PacketSpec<EmptyChunksCBPacket, ClientContext> SPEC = PacketSpec
            .clientbound(Identifier.ofEngine("empty_chunks"), ConnectionState.PLAY, CODEC)
            .handler((packet, context) -> {
                for (long packed : packet.positions()) {
                    context.world().acceptEmptyChunk(ChunkPos.unpackX(packed),
                            ChunkPos.unpackY(packed), ChunkPos.unpackZ(packed));
                }
            });

    @Override
    public PacketSpec<?, ?> spec() {
        return SPEC;
    }
}
