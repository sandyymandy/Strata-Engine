package engine.strata.server.network;

import engine.strata.common.entity.entities.PlayerEntity;
import engine.strata.common.entity.util.EntityKey;
import engine.strata.common.interaction.InteractionManager;
import engine.strata.common.network.packet.serverbound.PlayerInputSBPacket;
import engine.strata.common.world.World;

// ===============================================================
// ServerPlayer
// ===============================================================

/**
 * A player as the server holds them: the authority on where they are and what they
 * have done.
 *
 * <p>This is the side that moves. Intent arrives from a connection, the world
 * simulates it, and the resulting position is what everyone else is told. It is also
 * the only side that interacts with the world &mdash; breaking a block, grabbing a
 * body, running a block's behaviour &mdash; because those are decisions, and
 * decisions belong where they cannot be edited by whoever is running the client.
 *
 * <p>A client's copy of this same player is an {@code AbstractClientPlayer}, which
 * holds the answers rather than producing them.
 */
public class ServerPlayerEntity extends PlayerEntity {

    /**
     * Owns holding state, the block picker, and the routing between them. Per player,
     * because two players interacting at once must not share a cursor.
     */
    private final InteractionManager interactions = new InteractionManager(this);

    /**
     * The last input sequence applied, echoed back so the client knows which of its
     * own inputs the position it receives accounts for.
     */
    private int lastSequence;

    /** Inputs waiting to be applied, one per step. */
    private final ServerInputQueue inputs = new ServerInputQueue();

    public ServerPlayerEntity(EntityKey<?> key, World world) {
        super(key, world);
    }

    // ===============================================================
    // Tick
    // ===============================================================

    /**
     * Movement runs here and nowhere else, once per input consumed rather than once
     * per tick. That is the whole of what makes a client's prediction checkable: a
     * client runs one solver step per input it sends and replays the same way, so an
     * answer computed from a different number of steps is not an answer to the question
     * it asked. See {@link ServerInputQueue}.
     *
     * <p>Each input is applied, moved, stepped and then acted on, in that order. The
     * step is between movement and interaction deliberately &mdash; a reach check is
     * made against where the player now is rather than where they were when the tick
     * began, which is what this method has always claimed and only now does, since the
     * body used to be stepped after every entity had ticked.
     *
     * <p>Interaction runs per input rather than per tick because two inputs consumed in
     * one tick are two things the player really did. That is the opposite of a replay,
     * where the same input must not act twice.
     */
    @Override
    public void tick() {
        super.tick();

        inputs.beginTick();
        PlayerInputSBPacket input;
        while ((input = inputs.poll()) != null) {
            setHeadYaw(input.yaw());
            setHeadPitch(input.pitch());
            applyInput(clampAxis(input.forward()), clampAxis(input.strafe()),
                    clampAxis(input.vertical()), input.flags(), input.interactions());
            this.lastSequence = input.sequence();

            applyMovement();
            getWorld().getPhysicsManager().tickBody(this);
            interactions.tick(interactionInput());
        }
        /*
         * Nothing happens when the queue is empty, including no step. A neutral input
         * or a repeat would each advance this player past a point the client predicted,
         * which is the divergence the queue exists to remove.
         */
    }

    /**
     * Clamps a movement axis into range.
     *
     * <p>The axes are multiplied by a speed the server owns, so a client sending a
     * forward axis of a thousand would otherwise be sending a speed hack rather than an
     * input.
     */
    private static float clampAxis(float value) {
        if (Float.isNaN(value)) {
            return 0f;
        }
        return Math.max(-1f, Math.min(1f, value));
    }

    // ===============================================================
    // Access
    // ===============================================================

    /** @return the last input sequence applied, for the client to reconcile against. */
    public int lastSequence() {
        return lastSequence;
    }

    /** @return this player's interaction state. */
    public InteractionManager interactions() {
        return interactions;
    }

    /**
     * Takes an input off the connection, to be applied by a later tick.
     *
     * <p>Called as packets are drained, which is as many times in a tick as happened to
     * arrive — and that variance is exactly what must not reach the simulation. What
     * the tick does with them is one at a time, one step each.
     *
     * @param input the input as it arrived.
     */
    public void enqueueInput(PlayerInputSBPacket input) {
        inputs.offer(input);
    }

    /**
     * @return a one-line account of what the input stream did, for the shutdown log.
     *         Depth is latency the player felt; the rest are inputs the client stepped
     *         for and this side did not, each of which cost it a correction.
     */
    public String inputSummary() {
        return String.format(
                "%d waiting, %d skipped after reordering, %d stale, %d dropped",
                inputs.depth(), inputs.skippedCount(),
                inputs.staleCount(), inputs.droppedCount());
    }
}
