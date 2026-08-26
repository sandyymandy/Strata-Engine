package engine.strata.common.network.packet.serverbound;

import engine.strata.api.data.DataCodec;
import engine.strata.api.registry.Identifier;
import engine.strata.common.network.ConnectionState;
import engine.strata.common.network.context.ServerContext;
import engine.strata.common.network.packet.Packet;
import engine.strata.common.network.packet.PacketSpec;
import engine.strata.common.world.chunk.SectionPos;

// ===============================================================
// LodRequestSBPacket
// ===============================================================

/**
 * A coarse section the client wants and does not have.
 *
 * <p>Chunks are streamed unasked, and this is the opposite arrangement on purpose. A
 * chunk is simulation state the server had already decided to keep loaded around a
 * player, so it knows which ones to send; a coarse section is a picture, wanted at a
 * distance and a resolution that follow from a render distance and a camera the server
 * has no way to read. Asking is the only way the server finds out.
 *
 * <p>Level {@code 0} is refused rather than served. A level-0 section is a chunk, and
 * the client is sent chunks &mdash; answering here would mean two paths delivering the
 * same volume at the same detail, with nothing to say which of them the renderer
 * should believe.
 *
 * @param level    the detail level, {@code 1..}{@link SectionPos#MAX_LEVEL}.
 * @param x        section X in that level's grid.
 * @param y        section Y in that level's grid.
 * @param z        section Z in that level's grid.
 */
public record LodRequestSBPacket(int level, int x, int y, int z)
        implements Packet<ServerContext> {

    /**
     * @throws IllegalArgumentException if the level is not one a coarse section can
     *                                  be asked for.
     */
    public LodRequestSBPacket {
        if (level < 1 || level > SectionPos.MAX_LEVEL) {
            throw new IllegalArgumentException(
                    "Coarse section level out of range [1, "
                            + SectionPos.MAX_LEVEL + "]: " + level);
        }
    }

    public static final DataCodec<LodRequestSBPacket> CODEC = DataCodec.of(
            (packet, target) -> target
                    .putInt("l", packet.level())
                    .putInt("x", packet.x())
                    .putInt("y", packet.y())
                    .putInt("z", packet.z()),
            source -> new LodRequestSBPacket(
                    source.getInt("l"),
                    source.getInt("x"), source.getInt("y"), source.getInt("z")));

    /**
     * Nothing is generated here. This runs on the tick and a section costs about what a
     * chunk costs to make, so the request is handed to a worker and the answer goes out
     * when the world next publishes.
     */
    public static final PacketSpec<LodRequestSBPacket, ServerContext> SPEC = PacketSpec
            .serverbound(Identifier.ofEngine("lod_request"), ConnectionState.PLAY, CODEC)
            .handler((packet, context) -> context.requestLodSection(
                    packet.level(), packet.x(), packet.y(), packet.z()));

    @Override
    public PacketSpec<?, ?> spec() {
        return SPEC;
    }

    /** @return the section being asked for. */
    public SectionPos pos() {
        return new SectionPos(level, x, y, z);
    }
}
