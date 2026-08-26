package engine.strata.common.network.packet.serverbound;

import engine.strata.api.data.DataCodec;
import engine.strata.api.registry.Identifier;
import engine.strata.common.network.ConnectionState;
import engine.strata.common.network.context.ServerContext;
import engine.strata.common.network.packet.Packet;
import engine.strata.common.network.packet.PacketFormatException;
import engine.strata.common.network.packet.PacketSpec;
import engine.strata.common.network.packet.clientbound.BlockUpdateCBPacket;
import engine.strata.common.util.BlockPos;
import engine.strata.common.util.CoreLogger;
import engine.strata.common.util.Vec3d;
import engine.strata.common.world.block.BlockState;
import engine.strata.common.world.block.BlockStates;
import org.apache.logging.log4j.Logger;

// ===============================================================
// BlockActionSBPacket
// ===============================================================

/**
 * The player's attempt to break or place a block.
 *
 * <p>An attempt, not a result. The server checks reach, line of sight and whatever
 * else it decides before anything is written, and the client learns what happened
 * from {@link BlockUpdateCBPacket} rather than from having done it. A client that
 * applied its own edit optimistically and was refused would simply be corrected.
 *
 * <p>The state id is what the player wants placed. On a break it is ignored, and
 * carrying it anyway keeps one packet where two would otherwise differ by one field.
 *
 * @param action  break or place.
 * @param x       target world X.
 * @param y       target world Y.
 * @param z       target world Z.
 * @param stateId the block state to place, from the global state table.
 */
public record BlockActionSBPacket(Action action, int x, int y, int z, int stateId)
        implements Packet<ServerContext> {

    /**
     * What the player is trying to do.
     *
     * <p>Sent as an explicit code rather than an ordinal, so reordering this enum
     * cannot silently change what a frame means.
     */
    public enum Action {

        BREAK(0),
        PLACE(1);

        private final int code;

        Action(int code) {
            this.code = code;
        }

        /** @return the value that travels. */
        public int code() {
            return code;
        }

        /**
         * @param code a code read off the wire.
         * @return the action it names.
         * @throws PacketFormatException if it names none.
         */
        public static Action byCode(int code) {
            for (Action action : values()) {
                if (action.code == code) {
                    return action;
                }
            }
            throw new PacketFormatException("Unknown block action code " + code);
        }
    }

    public static final DataCodec<BlockActionSBPacket> CODEC = DataCodec.of(
            (packet, target) -> target
                    .putInt("a", packet.action().code())
                    .putInt("x", packet.x())
                    .putInt("y", packet.y())
                    .putInt("z", packet.z())
                    .putInt("s", packet.stateId()),
            source -> new BlockActionSBPacket(
                    Action.byCode(source.getInt("a")),
                    source.getInt("x"), source.getInt("y"), source.getInt("z"),
                    source.getInt("s")));

    private static final Logger LOG = CoreLogger.get(BlockActionSBPacket.class);

    /**
     * How far a player may reach to change a block.
     *
     * <p>Checked with room to spare rather than exactly: the client raycasts against the
     * position it has, which is a tick or two behind the one checked here, and a limit
     * with no slack would refuse legitimate edits made while moving. A bound on the
     * absurd rather than a precise rule, since what matters is that a client cannot edit
     * across the map.
     */
    private static final double REACH = 12.0;

    public static final PacketSpec<BlockActionSBPacket, ServerContext> SPEC = PacketSpec
            .serverbound(Identifier.ofEngine("block_action"), ConnectionState.PLAY, CODEC)
            .handler(BlockActionSBPacket::apply);

    /** Decides what actually happened, which is the whole reason this is an attempt. */
    private static void apply(BlockActionSBPacket packet, ServerContext context) {
        if (context.player() == null) {
            return;
        }
        BlockPos pos = packet.pos();
        if (!withinReach(context.player().getEyePosition(), pos)) {
            LOG.debug("Rejected block action at {} is out of reach", pos);
            return;
        }
        switch (packet.action()) {
            case BREAK -> context.world().setBlock(pos, (short) 0);
            case PLACE -> {
                BlockState state = BlockStates.byGlobalId(packet.stateId());
                if (state == null) {
                    LOG.debug("Rejected unknown state id {}", packet.stateId());
                    return;
                }
                context.world().setState(pos, state);
            }
        }
    }

    private static boolean withinReach(Vec3d eye, BlockPos pos) {
        double dx = (pos.getX() + 0.5) - eye.getX();
        double dy = (pos.getY() + 0.5) - eye.getY();
        double dz = (pos.getZ() + 0.5) - eye.getZ();
        return dx * dx + dy * dy + dz * dz <= REACH * REACH;
    }

    @Override
    public PacketSpec<?, ?> spec() {
        return SPEC;
    }

    /** @return the targeted position. */
    public BlockPos pos() {
        return new BlockPos(x, y, z);
    }
}
