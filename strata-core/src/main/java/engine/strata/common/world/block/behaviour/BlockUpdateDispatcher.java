package engine.strata.common.world.block.behaviour;

import engine.strata.common.registries.BlockRegistry;
import engine.strata.common.util.BlockPos;
import engine.strata.common.util.CoreLogger;
import engine.strata.common.world.World;
import engine.strata.common.world.block.Block;
import org.apache.logging.log4j.Logger;

// ===============================================================
// BlockUpdateDispatcher
// ===============================================================

/**
 * Fires the placement, removal, and neighbour hooks around a block write.
 *
 * <p>Driven from {@code World.setBlock}, the single funnel every gameplay block
 * change passes through. World generation deliberately does not come through here:
 * it writes straight into {@code Chunk.setBlock}, so filling a chunk with terrain
 * never fires a hook and never cascades a neighbour update, which is what keeps
 * generation at its current cost.
 *
 * <p>Behaviours are allowed to write blocks from inside a hook &mdash; that is how
 * unsupported sand falls or a redstone chain propagates &mdash; so dispatch is
 * re-entrant. Two things follow from that:
 *
 * <ul>
 *   <li>A cursor per nesting level, because an inner dispatch would otherwise
 *       re-point the cursor the outer frame is still using.</li>
 *   <li>A depth cap, because a pair of blocks that update each other would
 *       otherwise recurse until the stack overflowed. Hitting the cap is a bug in
 *       a behaviour, so it is logged with the position rather than silently
 *       swallowed.</li>
 * </ul>
 */
public final class BlockUpdateDispatcher {

    private static final Logger LOG = CoreLogger.get(BlockUpdateDispatcher.class);

    /**
     * How deep a cascade of behaviour-driven block writes may nest.
     *
     * <p>Generous for legitimate chains — falling sand settling onto a pressure
     * plate that opens a door is three — and far below the depth at which the stack
     * is at risk.
     */
    private static final int MAX_CASCADE_DEPTH = 8;

    /** The six directions a neighbour update propagates to. */
    private static final BlockPos.Direction[] NEIGHBOURS = BlockPos.Direction.values();

    private final World world;

    /** One cursor per nesting level, allocated lazily and then reused. */
    private final BlockContext[] contexts = new BlockContext[MAX_CASCADE_DEPTH];

    private int depth;

    /**
     * @param world the world whose block updates this dispatcher serves.
     */
    public BlockUpdateDispatcher(World world) {
        this.world = world;
    }

    // ===============================================================
    // Write lifecycle
    // ===============================================================

    /**
     * Fires {@link BlockBehaviour#onBroken} for the block about to be overwritten.
     *
     * <p>Called before the write so the outgoing block can still read its own state
     * and position.
     *
     * @param pos      the position about to change.
     * @param outgoing the block currently there.
     */
    public void beforeWrite(BlockPos pos, Block outgoing) {
        if (outgoing == null || !outgoing.hasBehaviour()) {
            return;
        }
        BlockContext ctx = enter(pos, outgoing);
        if (ctx == null) {
            return;
        }
        try {
            outgoing.getBehaviour().onBroken(ctx);
        } catch (RuntimeException e) {
            LOG.error("onBroken failed for {} at {}",
                    outgoing.getId(), pos, e);
        } finally {
            exit(ctx);
        }
    }

    /**
     * Fires {@link BlockBehaviour#onPlaced} for the newly written block, then
     * notifies its six neighbours.
     *
     * @param pos      the position that changed.
     * @param incoming the block now there.
     */
    public void afterWrite(BlockPos pos, Block incoming) {
        if (incoming != null && incoming.hasBehaviour()) {
            BlockContext ctx = enter(pos, incoming);
            if (ctx != null) {
                try {
                    incoming.getBehaviour().onPlaced(ctx);
                } catch (RuntimeException e) {
                    LOG.error("onPlaced failed for {} at {}",
                            incoming.getId(), pos, e);
                } finally {
                    exit(ctx);
                }
            }
        }
        notifyNeighbours(pos);
    }

    // ===============================================================
    // Neighbour propagation
    // ===============================================================

    /**
     * Tells each of the six adjacent blocks that this position changed.
     *
     * <p>Only blocks that declare behaviour are consulted, so a change surrounded by
     * plain stone costs six id lookups and nothing else.
     *
     * @param changed the position that changed.
     */
    public void notifyNeighbours(BlockPos changed) {
        for (BlockPos.Direction direction : NEIGHBOURS) {
            BlockPos neighbourPos = changed.offset(direction);
            Block neighbour = blockAt(neighbourPos);
            if (neighbour == null || !neighbour.hasBehaviour()) {
                continue;
            }

            BlockContext ctx = enter(neighbourPos, neighbour);
            if (ctx == null) {
                return;
            }
            try {
                /*
                 * The direction is reported as seen from the neighbour, so a
                 * behaviour reads it as "the change came from over there" rather
                 * than having to invert it itself.
                 */
                neighbour.getBehaviour().onNeighbourChanged(ctx, direction.getOpposite());
            } catch (RuntimeException e) {
                LOG.error("onNeighbourChanged failed for {} at {}",
                        neighbour.getId(), neighbourPos, e);
            } finally {
                exit(ctx);
            }
        }
    }

    // ===============================================================
    // Nesting
    // ===============================================================

    /**
     * Binds a cursor for this nesting level.
     *
     * @return the bound cursor, or {@code null} when the cascade cap is reached.
     */
    private BlockContext enter(BlockPos pos, Block block) {
        if (depth >= MAX_CASCADE_DEPTH) {
            LOG.error("Block update cascade exceeded {} levels at {} "
                            + "({}); a behaviour is updating blocks that update it back",
                    MAX_CASCADE_DEPTH, pos, block.getId());
            return null;
        }
        BlockContext ctx = contexts[depth];
        if (ctx == null) {
            ctx = new BlockContext();
            contexts[depth] = ctx;
        }
        depth++;
        ctx.bind(world, pos, world.getState(pos));
        return ctx;
    }

    private void exit(BlockContext ctx) {
        ctx.unbind();
        depth--;
    }

    private Block blockAt(BlockPos pos) {
        short id = world.getBlockId(pos);
        return id == BlockRegistry.AIR.getNumericId() ? null : BlockRegistry.getByNumericId(id);
    }
}
