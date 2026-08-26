package engine.strata.client.network;

import engine.strata.common.entity.entities.PlayerEntity;
import engine.strata.common.entity.util.EntityKey;
import engine.strata.common.world.World;

// ===============================================================
// AbstractClientPlayer
// ===============================================================

/**
 * A player as a client holds them: a record of answers, not a source of them.
 *
 * <p>Whether this is the person at the keyboard or somebody else on the server, a
 * client's copy of a player is answerable to the server for where it ends up. It runs
 * no interaction at all: breaking, placing and grabbing are decisions, and decisions
 * belong where they cannot be edited by whoever is running the client.
 *
 * <p>Movement is the one place the subclasses genuinely differ.
 * {@link ClientPlayerEntity} is the one whose keys are being read, so it is the source
 * of the intent that is sent and may run that intent locally before the answer comes
 * back &mdash; a player who moved a round trip after asking to would be unplayable.
 * {@link OtherClientPlayerEntity} is simply told, having no input this side could run
 * early.
 */
public abstract class AbstractClientPlayerEntity extends PlayerEntity {

    /** The last input sequence the server has confirmed for this player. */
    private int acknowledgedSequence;

    protected AbstractClientPlayerEntity(EntityKey<?> key, World world) {
        super(key, world);
    }

    // ===============================================================
    // Server updates
    // ===============================================================

    /**
     * Applies an authoritative position outright.
     *
     * <p>What the local player does with an answer whenever prediction is held or has
     * failed. Its predicted path does not come through here: it snaps the physics body
     * instead, because a position without the momentum that produced it is not a state
     * the solver can carry on from.
     *
     * <p>A remote player takes {@link OtherClientPlayerEntity#applyServerUpdate}
     * rather than this. What arrives for one is a snapshot to interpolate between and
     * carries no sequence, because there was never an input of this client's for it to
     * account for.
     *
     * @param x        authoritative world X.
     * @param y        authoritative world Y.
     * @param z        authoritative world Z.
     * @param sequence the last input this position accounts for.
     */
    public void applyServerPosition(double x, double y, double z, int sequence) {
        setPosition(x, y, z);
        this.acknowledgedSequence = sequence;
    }

    /**
     * Records how far the server has got without moving the player.
     *
     * <p>The predicting path's version of the above: the answer agreed with what was
     * predicted, so there is nothing to move, but which inputs are now settled is
     * still worth knowing.
     *
     * @param sequence the last input the server has accounted for.
     */
    public void acknowledge(int sequence) {
        this.acknowledgedSequence = sequence;
    }

    /** @return the last input sequence the server has confirmed. */
    public int acknowledgedSequence() {
        return acknowledgedSequence;
    }
}
