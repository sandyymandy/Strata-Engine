package engine.strata.common.world;

// ===============================================================
// StreamingListener
// ===============================================================

/**
 * Notified whenever a world finishes reconciling the chunks resident around a
 * player.
 *
 * <p>Chunk streaming is the one place the simulation knows the player has moved
 * far enough for a coarse-grained rebuild to be worth doing, and other systems
 * want that same signal &mdash; a view keeping distant terrain in step with the
 * player, for instance. Handing them a listener rather than a named collaborator
 * keeps the direction of knowledge right: the world announces what it did, and
 * takes no interest in who is listening or what they do about it.
 *
 * <p><strong>Called on the world's streaming thread, not the tick thread.</strong>
 * That is deliberate and is the reason this hook exists at all: the work a listener
 * does here is typically as expensive as the streaming pass itself, and running it
 * on the tick would stall the simulation every time the player crossed a chunk
 * boundary. An implementation must therefore be safe to run off-tick, and must not
 * assume it is alone with any state the tick also touches.
 */
@FunctionalInterface
public interface StreamingListener {

    /**
     * Called after a streaming pass has requested and released chunks around a
     * position.
     *
     * @param centerX the world X the pass was centred on.
     * @param centerY the world Y the pass was centred on.
     * @param centerZ the world Z the pass was centred on.
     */
    void onStreamingPass(double centerX, double centerY, double centerZ);
}
