package engine.strata.client.network;

import engine.helios.physics.PhysicsManager;
import engine.helios.physics.entity.EntityBody;
import engine.strata.client.network.PredictedInputRing.PredictedInput;
import engine.strata.common.interaction.InteractionInput;
import engine.strata.common.network.packet.clientbound.PlayerPositionCBPacket;
import engine.strata.common.network.packet.serverbound.PlayerInputSBPacket;
import engine.strata.common.util.CoreLogger;
import engine.strata.common.util.Vec3d;
import engine.strata.common.world.ClientWorld;
import org.apache.logging.log4j.Logger;

// ===============================================================
// ClientPrediction
// ===============================================================

/**
 * Moves the player when the key is pressed, and reconciles with the server afterwards.
 *
 * <p>Without it the client sends an input and waits to be told where that put it — a
 * player who moves a round trip after asking to, which is unplayable above zero latency.
 *
 * <p>{@link PredictedInputRing} holds movement and nothing else, so a correction cannot
 * replay a place action a dozen times. Look angles are stored per entry and re-applied
 * only for the replay: the server turns each input by the yaw sent with it, but a view
 * that yanked on every correction is the most noticeable thing a prediction bug can do.
 *
 * <p>Each entry holds the position believed <em>after</em> applying it, and the check at
 * {@code lastSequence} is against that rather than against where the player is now.
 */
public final class ClientPrediction {

    private static final Logger LOG = CoreLogger.get(ClientPrediction.class);

    /**
     * How far the answer may sit from the prediction before correcting, in blocks. Not
     * zero, because a correction the player cannot see is not worth the discontinuity;
     * small, because a real desync under the threshold is one they can see and cannot fix.
     */
    static final double CORRECTION_THRESHOLD = 0.05;

    /** {@link #lastReconciled} before any answer has arrived, so sequence 0 is news. */
    private static final int NOTHING_RECONCILED = Integer.MIN_VALUE;

    private final ClientPlayerEntity player;
    private final ClientWorld world;
    private final PredictedInputRing ring = new PredictedInputRing();

    /** The highest sequence an answer has been acted on for. */
    private int lastReconciled = NOTHING_RECONCILED;

    private boolean failed;
    private int corrections;
    private int replayedSteps;

    public ClientPrediction(ClientPlayerEntity player, ClientWorld world) {
        this.player = player;
        this.world = world;
    }

    // ===============================================================
    // Recording
    // ===============================================================

    /**
     * Remembers a sent-and-predicted input and where it landed. Called after the world
     * has stepped. An input sent on a tick that did not predict — the ground under the
     * player had not arrived — is not recorded, so the answer for it is applied outright.
     */
    public void record(PlayerInputSBPacket intent) {
        if (failed || !world.predictedThisTick()) {
            return;
        }
        Vec3d pos = player.getPosition();
        boolean stored = ring.add(new PredictedInput(
                intent.sequence(),
                intent.forward(), intent.strafe(), intent.vertical(), intent.flags(),
                intent.yaw(),
                pos.getX(), pos.getY(), pos.getZ()));
        if (!stored) {
            fail();
        }
    }

    // ===============================================================
    // Reconciling
    // ===============================================================

    /**
     * Takes the server's answer and decides what, if anything, to do about it: ignore a
     * sequence already settled, apply outright one that was never predicted, do nothing
     * when it agrees, and otherwise snap the body and replay everything after it.
     */
    public void onServerPosition(PlayerPositionCBPacket packet) {
        if (isSettled(packet.lastSequence())) {
            return;
        }
        lastReconciled = packet.lastSequence();

        PredictedInput predicted = ring.dropThrough(packet.lastSequence());
        player.acknowledge(packet.lastSequence());

        if (failed || predicted == null) {
            snapTo(packet);
            return;
        }
        if (!exceedsThreshold(packet.x() - predicted.x(),
                packet.y() - predicted.y(),
                packet.z() - predicted.z())) {
            return;
        }

        corrections++;
        snapTo(packet);
        replay();
    }

    /**
     * Whether this answer was already dealt with. The server publishes every tick, so a
     * tick that consumed no new input repeats its sequence; acting on the repeat finds
     * the entry already dropped, reads as never-predicted, and snaps a correctly
     * predicted player backwards. Also makes reconciliation indifferent to arrival order.
     */
    private boolean isSettled(int sequence) {
        return lastReconciled != NOTHING_RECONCILED && sequence <= lastReconciled;
    }

    /** @return whether a gap between predicted and authoritative is worth correcting. */
    static boolean exceedsThreshold(double dx, double dy, double dz) {
        return dx * dx + dy * dy + dz * dz > CORRECTION_THRESHOLD * CORRECTION_THRESHOLD;
    }

    /**
     * Overwrites the player's physics state with the server's. Through the body, because a
     * position without the momentum that produced it is not a state the solver can carry
     * on from.
     */
    private void snapTo(PlayerPositionCBPacket packet) {
        EntityBody body = body();
        if (body == null) {
            player.applyServerPosition(packet.x(), packet.y(), packet.z(),
                    packet.lastSequence());
            return;
        }
        body.snapTo(packet.x(), packet.y(), packet.z(),
                packet.velX(), packet.velY(), packet.velZ(), packet.onGround());
    }

    /**
     * Re-runs every unanswered input from the corrected state. Live look angles are
     * restored afterwards: a replay borrows an old yaw but must not leave the view there.
     */
    private void replay() {
        float liveYaw = player.getHeadYaw();
        for (PredictedInput entry : ring.drainPending()) {
            player.setHeadYaw(entry.yaw());
            player.applyInput(entry.forward(), entry.strafe(), entry.vertical(),
                    entry.flags(), InteractionInput.NONE);
            player.replayMovement();
            world.replayPredicted();
            replayedSteps++;

            /* Carrying where the replay put it; the next answer compares against these. */
            Vec3d landed = player.getPosition();
            ring.add(entry.landingAt(landed.getX(), landed.getY(), landed.getZ()));
        }
        player.setHeadYaw(liveYaw);
    }

    /** Not recovered from: a client this far ahead has a worse problem than prediction. */
    private void fail() {
        failed = true;
        ring.clear();
        LOG.error("{} inputs unacknowledged; prediction "
                + "off, positions applied as received", PredictedInputRing.DEFAULT_CAPACITY);
    }

    private EntityBody body() {
        PhysicsManager physics = world.getPhysicsManager();
        return physics == null ? null : physics.bodyOf(player);
    }

    // ===============================================================
    // Access
    // ===============================================================

    public int unacknowledgedCount() {
        return ring.size();
    }

    public int corrections() {
        return corrections;
    }

    public int replayedSteps() {
        return replayedSteps;
    }

    public boolean hasFailed() {
        return failed;
    }
}
