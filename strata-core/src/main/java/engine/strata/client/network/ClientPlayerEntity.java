package engine.strata.client.network;

import engine.strata.common.entity.util.EntityKey;
import engine.strata.common.world.World;

// ===============================================================
// ClientPlayer
// ===============================================================

/**
 * The player at this keyboard: the one whose intent is sampled and sent, and whose
 * eyes the camera looks through.
 *
 * <p>Exactly one of these exists per client. Where it ends up is still the server's
 * answer rather than its own, but because this process produces the input it can work
 * out that answer early instead of waiting to be told it &mdash; and be corrected on
 * the rare occasions it was wrong. That is the whole of the difference between it and
 * an {@link OtherClientPlayerEntity}, which has no input here to run.
 *
 * <p>Its look angles are the exception to being told everything. The camera turns
 * this player directly, because a view that waited for a round trip before turning
 * would feel broken at any latency, and because look angles ask nothing of the world:
 * they are sent as part of the next intent, and the server takes them as given.
 */
public final class ClientPlayerEntity extends AbstractClientPlayerEntity {

    public ClientPlayerEntity(EntityKey<?> key, World world) {
        super(key, world);
    }

    /**
     * Runs the morph keys, which are presentation and therefore this side's to
     * apply: nothing in the world depends on what a player looks like.
     *
     * <p>Movement runs here too, in the same order the authoritative side runs it —
     * intent turned into a wish, then the world's step integrating it — so that what
     * this side predicts is what the server will independently conclude. What does
     * <em>not</em> run is interaction: breaking and placing are decisions, they are
     * sent once and answered once, and a correction that replayed them would replay
     * the decision with them.
     */
    @Override
    public void tick() {
        super.tick();
        applyMovement();
        applyMorph();
    }

    /**
     * Re-applies this player's movement for one already-sent input.
     *
     * <p>Exists because {@code applyMovement} is the authoritative side's to call and
     * is protected accordingly, while a replay is driven from outside the player by
     * {@link ClientPrediction}. Same call, named for the one caller entitled to make
     * it out of tick order.
     */
    public void replayMovement() {
        applyMovement();
    }
}
