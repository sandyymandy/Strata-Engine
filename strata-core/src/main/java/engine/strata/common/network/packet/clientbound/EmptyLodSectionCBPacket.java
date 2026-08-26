package engine.strata.common.network.packet.clientbound;

import engine.strata.api.data.DataCodec;
import engine.strata.api.registry.Identifier;
import engine.strata.common.network.ConnectionState;
import engine.strata.common.network.context.ClientContext;
import engine.strata.common.network.packet.Packet;
import engine.strata.common.network.packet.PacketSpec;
import engine.strata.common.world.chunk.SectionPos;

// ===============================================================
// EmptyLodSectionCBPacket
// ===============================================================

/**
 * A coarse section that is entirely air.
 *
 * <p>The answer to a request, and not the absence of one. A section that resolves
 * empty is <em>finished</em>: it will never have geometry, and the renderer is
 * entitled to stop a coarser section covering the volume on the strength of that. A
 * section that has simply not arrived is finished with nothing, and the volume must
 * stay covered until it is. Sending nothing for the first makes it indistinguishable
 * from the second, and the renderer then has to assume the second forever.
 *
 * <p>The same reasoning as {@link EmptyChunksCBPacket}, and it matters more here:
 * a coarse ring reaches hundreds of chunks out and most of what it covers is sky, so
 * the empty answer is the common one rather than the exception.
 *
 * @param level the detail level, {@code 1..}{@link SectionPos#MAX_LEVEL}.
 * @param x     section X in that level's grid.
 * @param y     section Y in that level's grid.
 * @param z     section Z in that level's grid.
 */
public record EmptyLodSectionCBPacket(int level, int x, int y, int z)
        implements Packet<ClientContext> {

    /**
     * @throws IllegalArgumentException if the level is not one a coarse section can
     *                                  be sent for.
     */
    public EmptyLodSectionCBPacket {
        if (level < 1 || level > SectionPos.MAX_LEVEL) {
            throw new IllegalArgumentException(
                    "Coarse section level out of range [1, "
                            + SectionPos.MAX_LEVEL + "]: " + level);
        }
    }

    public static final DataCodec<EmptyLodSectionCBPacket> CODEC = DataCodec.of(
            (packet, target) -> target
                    .putInt("l", packet.level())
                    .putInt("x", packet.x())
                    .putInt("y", packet.y())
                    .putInt("z", packet.z()),
            source -> new EmptyLodSectionCBPacket(
                    source.getInt("l"),
                    source.getInt("x"), source.getInt("y"), source.getInt("z")));

    public static final PacketSpec<EmptyLodSectionCBPacket, ClientContext> SPEC = PacketSpec
            .clientbound(Identifier.ofEngine("empty_lod_section"), ConnectionState.PLAY, CODEC)
            .handler((packet, context) -> context.lod().acceptEmptySection(
                    packet.level(), packet.x(), packet.y(), packet.z()));

    @Override
    public PacketSpec<?, ?> spec() {
        return SPEC;
    }

    /** @return the section that holds nothing. */
    public SectionPos pos() {
        return new SectionPos(level, x, y, z);
    }
}
