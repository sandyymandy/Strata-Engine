package engine.strata.common.network.packet.clientbound;

import engine.strata.api.data.DataCodec;
import engine.strata.api.registry.Identifier;
import engine.strata.common.network.ConnectionState;
import engine.strata.common.network.context.ClientContext;
import engine.strata.common.network.packet.Packet;
import engine.strata.common.network.packet.PacketSpec;
import engine.strata.common.util.BlockPos;
import engine.strata.common.util.CoreLogger;
import engine.strata.common.world.block.BlockState;
import engine.strata.common.world.block.BlockStates;
import org.apache.logging.log4j.Logger;

// ===============================================================
// BlockUpdateCBPacket
// ===============================================================

/**
 * A block that has changed, and what it is now.
 *
 * <p>This is what a mirror world's {@code setBlock} was written for: it applies the
 * change and fires none of the placement, removal or neighbour hooks, because the
 * server has already run them and their consequences arrive as further updates. A
 * client that ran them too would be a client deciding game rules, and would disagree
 * with the server the moment a rule was interesting.
 *
 * <p>Carries a state id rather than a block id, so a rotated stair or a powered rail
 * arrives as itself rather than as a default that then needs correcting.
 *
 * @param x       world X.
 * @param y       world Y.
 * @param z       world Z.
 * @param stateId the new state, from the global state table.
 */
public record BlockUpdateCBPacket(int x, int y, int z, int stateId)
        implements Packet<ClientContext> {

    public static final DataCodec<BlockUpdateCBPacket> CODEC = DataCodec.of(
            (packet, target) -> target
                    .putInt("x", packet.x())
                    .putInt("y", packet.y())
                    .putInt("z", packet.z())
                    .putInt("s", packet.stateId()),
            source -> new BlockUpdateCBPacket(
                    source.getInt("x"), source.getInt("y"), source.getInt("z"),
                    source.getInt("s")));

    private static final Logger LOG = CoreLogger.get(BlockUpdateCBPacket.class);

    public static final PacketSpec<BlockUpdateCBPacket, ClientContext> SPEC = PacketSpec
            .clientbound(Identifier.ofEngine("block_update"), ConnectionState.PLAY, CODEC)
            .handler((packet, context) -> {
                BlockState state = BlockStates.byGlobalId(packet.stateId());
                if (state == null) {
                    LOG.warn("Update at {} names unknown state {}",
                            packet.pos(), packet.stateId());
                    return;
                }
                context.world().setState(packet.pos(), state);
            });

    @Override
    public PacketSpec<?, ?> spec() {
        return SPEC;
    }

    /** @return the changed position. */
    public BlockPos pos() {
        return new BlockPos(x, y, z);
    }
}
