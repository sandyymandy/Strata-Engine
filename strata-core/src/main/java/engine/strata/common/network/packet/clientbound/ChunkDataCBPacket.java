package engine.strata.common.network.packet.clientbound;

import engine.strata.api.data.DataCodec;
import engine.strata.api.registry.Identifier;
import engine.strata.common.network.ConnectionState;
import engine.strata.common.network.context.ClientContext;
import engine.strata.common.network.packet.Packet;
import engine.strata.common.network.packet.PacketSpec;
import engine.strata.common.util.CoreLogger;
import engine.strata.common.world.chunk.ChunkPos;
import org.apache.logging.log4j.Logger;

// ===============================================================
// ChunkDataCBPacket
// ===============================================================

/**
 * A chunk, for a mirror world to hold.
 *
 * <p>The payload is the chunk's stored form &mdash; the same bytes the save format
 * writes, produced and read by the same codec. That is worth more than the bytes it
 * saves: the format is already versioned, already migratable, and already tested
 * against real worlds, and a chunk that has travelled is by construction a chunk that
 * could be saved. Two encodings of the same thing would have drifted.
 *
 * <p>Opaque here on purpose. This packet does not decode the payload, because the
 * side that receives it is the side that knows what to build from it, and a packet
 * that understood chunk internals would have to be changed every time they moved.
 *
 * @param x       chunk X.
 * @param y       chunk Y.
 * @param z       chunk Z.
 * @param payload the encoded chunk.
 */
public record ChunkDataCBPacket(int x, int y, int z, byte[] payload)
        implements Packet<ClientContext> {

    /**
     * @throws IllegalArgumentException if there is no payload. A chunk packet with
     *                                  nothing in it is a bug at the sender, and
     *                                  finding it here beats finding it as an empty
     *                                  chunk in the world.
     */
    public ChunkDataCBPacket {
        if (payload == null || payload.length == 0) {
            throw new IllegalArgumentException(
                    "Chunk [" + x + ", " + y + ", " + z + "] has no payload");
        }
    }

    public static final DataCodec<ChunkDataCBPacket> CODEC = DataCodec.of(
            (packet, target) -> target
                    .putInt("x", packet.x())
                    .putInt("y", packet.y())
                    .putInt("z", packet.z())
                    .putBytes("d", packet.payload()),
            source -> new ChunkDataCBPacket(
                    source.getInt("x"), source.getInt("y"), source.getInt("z"),
                    source.getBytes("d")));

    private static final Logger LOG = CoreLogger.get(ChunkDataCBPacket.class);

    public static final PacketSpec<ChunkDataCBPacket, ClientContext> SPEC = PacketSpec
            .clientbound(Identifier.ofEngine("chunk_data"), ConnectionState.PLAY, CODEC)
            .handler((packet, context) -> {
                try {
                    context.world().acceptChunk(packet.x(), packet.y(), packet.z(),
                            packet.payload());
                } catch (RuntimeException malformed) {
                    /*
                     * A chunk that will not decode is a protocol problem rather than a
                     * world one: the rest of the connection is still worth reading, and
                     * the hole this leaves is visible enough to report.
                     */
                    LOG.error("Chunk [{}, {}, {}] did not decode",
                            packet.x(), packet.y(), packet.z(), malformed);
                }
            });

    @Override
    public PacketSpec<?, ?> spec() {
        return SPEC;
    }

    /** @return the chunk position this data is for. */
    public ChunkPos pos() {
        return new ChunkPos(x, y, z);
    }
}
