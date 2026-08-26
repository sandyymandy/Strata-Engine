package engine.strata.common.world.block.behaviour;

import engine.strata.api.event.EventResult;
import engine.strata.common.entity.Entity;
import engine.strata.common.entity.entities.PlayerEntity;
import engine.strata.common.util.BlockPos;
import engine.strata.common.util.Vec3d;
import engine.strata.common.world.block.Properties;

// ===============================================================
// ConveyorBehaviour
// ===============================================================

/**
 * Pushes whatever stands on it along a fixed horizontal direction.
 *
 * <p>The worked example for behaviour-on-the-type. A conveyor belt is exactly the
 * kind of block a block-entity design would give a heap object and a tick
 * registration to, and it needs neither: the push is a function of the block type
 * and the entity's current velocity, so one shared instance serves every belt in
 * the world and a belt with nobody on it costs literally nothing &mdash; there is
 * no list it sits in to be walked.
 *
 * <p>Stateless and therefore safe to share, as {@link BlockBehaviour} requires.
 *
 * <p>The direction is read from {@link Properties#HORIZONTAL_FACING}, so this one
 * shared instance serves every orientation and every belt in the world. Interacting
 * rotates the belt, which is a state change that persists because chunk storage
 * carries state ids.
 */
public final class ConveyorBehaviour implements BlockBehaviour {

    /** Target speed along the belt, in blocks per second. */
    private static final double BELT_SPEED = 6.0;

    /**
     * How sharply an entity is pulled toward belt speed each tick.
     *
     * <p>Blended rather than assigned so a player retains some control and is not
     * simply teleported to the belt's velocity, and so stepping on or off is smooth
     * instead of a jolt.
     */
    private static final double ACCELERATION = 0.25;

    @Override
    public EventResult onInteract(BlockContext ctx, PlayerEntity player) {
        /*
         * Rotating the belt is a state change, which is only meaningful now that
         * chunk storage carries state ids: before, the new facing had nowhere to
         * live and would have been lost on the next read.
         */
        ctx.setState(ctx.state().cycle(Properties.HORIZONTAL_FACING));
        return EventResult.ALLOW;
    }

    @Override
    public void onEntityStandingOn(BlockContext ctx, Entity entity) {
        Vec3d velocity = entity.getVelocity();
        if (velocity == null) {
            return;
        }

        BlockPos.Direction direction = ctx.state().get(Properties.HORIZONTAL_FACING);
        double targetX = direction.getOffsetX() * BELT_SPEED;
        double targetZ = direction.getOffsetZ() * BELT_SPEED;

        /*
         * Vertical velocity is left untouched: the belt moves things along, it does
         * not interfere with gravity, jumping, or falling onto it.
         */
        entity.setVelocity(
                velocity.getX() + (targetX - velocity.getX()) * ACCELERATION,
                velocity.getY(),
                velocity.getZ() + (targetZ - velocity.getZ()) * ACCELERATION);
    }
}
