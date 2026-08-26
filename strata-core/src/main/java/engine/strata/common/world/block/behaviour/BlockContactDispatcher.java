package engine.strata.common.world.block.behaviour;

import engine.strata.common.entity.Entity;
import engine.strata.common.registries.BlockRegistry;
import engine.strata.common.util.BlockPos;
import engine.strata.common.util.Vec3d;
import engine.strata.common.world.World;
import engine.strata.common.world.block.Block;

// ===============================================================
// BlockContactDispatcher
// ===============================================================

/**
 * Fires {@link BlockBehaviour#onEntityInside} for the blocks each entity touches.
 *
 * <p>Replaces the block-entity approach of walking a registry of ticking instances.
 * Nothing is registered and nothing is iterated: the entity pass already knows
 * where every entity is, so contact is resolved from the position it already has.
 * A conveyor belt with nobody on it therefore costs exactly zero &mdash; there is
 * no list it sits in to be visited.
 *
 * <p>Two cells are probed per entity: the one containing its feet, and the one
 * directly below. The block below is what a conveyor or an ice patch acts through,
 * while the containing cell covers blocks an entity stands inside such as a fluid
 * or a field. Deduplicated so a behaviour never fires twice for one entity in one
 * tick.
 *
 * <p>Called from the world tick before the physics step, so a velocity change made
 * by a behaviour is consumed by the same tick's simulation rather than showing up
 * one frame late.
 */
public final class BlockContactDispatcher {

    private static final org.apache.logging.log4j.Logger LOG =
            engine.strata.common.util.CoreLogger.get(BlockContactDispatcher.class);

    /**
     * How far below the feet to probe for a supporting block.
     *
     * <p>Small enough to stay inside the cell directly beneath, so an entity is not
     * pushed by a belt it is hovering well above, and large enough to survive the
     * sub-block gap the character controller keeps between feet and ground.
     */
    private static final double SUPPORT_PROBE_DEPTH = 0.15;

    /** One cursor, re-pointed per call. See {@link BlockContext} for why. */
    private final BlockContext context = new BlockContext();

    private final World world;

    /**
     * @param world the world whose entities this dispatcher serves.
     */
    public BlockContactDispatcher(World world) {
        this.world = world;
    }

    /**
     * Resolves and dispatches block contact for one entity.
     *
     * @param entity the entity to test.
     */
    public void dispatch(Entity entity) {
        Vec3d position = entity.getPosition();
        if (position == null) {
            return;
        }

        int cellX = (int) Math.floor(position.getX());
        int cellZ = (int) Math.floor(position.getZ());
        int feetCellY = (int) Math.floor(position.getY());
        int belowCellY = (int) Math.floor(position.getY() - SUPPORT_PROBE_DEPTH);

        fire(entity, cellX, feetCellY, cellZ, Contact.INSIDE);

        /*
         * Only probe below when it is a different cell. Standing well inside a block
         * puts both probes in the same place, and the two hooks describe different
         * situations, so firing both for one cell would be wrong as well as wasteful.
         */
        if (belowCellY != feetCellY) {
            fire(entity, cellX, belowCellY, cellZ, Contact.STANDING_ON);
        }
    }

    /** Which of the two contact hooks a probe corresponds to. */
    private enum Contact {
        /** The entity is within this block's own cell. */
        INSIDE,
        /** This block supports the entity from below. */
        STANDING_ON
    }

    /**
     * Fires the appropriate contact hook for one cell, if the block there has
     * behaviour.
     */
    private void fire(Entity entity, int x, int y, int z, Contact contact) {
        short blockId = world.getBlockId(new BlockPos(x, y, z));
        if (blockId == BlockRegistry.AIR.getNumericId()) {
            return;
        }

        Block block = BlockRegistry.getByNumericId(blockId);
        if (block == null || !block.hasBehaviour()) {
            return;
        }

        BlockPos pos = new BlockPos(x, y, z);
        context.bind(world, pos, world.getState(pos));
        try {
            if (contact == Contact.INSIDE) {
                block.getBehaviour().onEntityInside(context, entity);
            } else {
                block.getBehaviour().onEntityStandingOn(context, entity);
            }
        } catch (RuntimeException e) {
            LOG.error("{} hook failed for {} at {}",
                    contact, block.getId(), pos, e);
        } finally {
            /*
             * Unbind even when the behaviour threw, so a subsequent stale read fails
             * with the context's own diagnostic rather than silently reporting
             * whichever block was last bound.
             */
            context.unbind();
        }
    }
}
