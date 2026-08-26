package engine.strata.common.network.context;

// ===============================================================
// RemotePlayers
// ===============================================================

/**
 * The other people in the world, as a client holds them.
 *
 * <p>Entity ids and primitives rather than entities, so {@code common} does not have to
 * name the client's own player classes to describe what happened to one.
 */
public interface RemotePlayers {

    void spawn(int entityId, double x, double y, double z, float yaw, float pitch);

    void move(int entityId, double x, double y, double z, float yaw, float pitch,
              boolean onGround);

    /** Out of view or off the server; a client does the same thing either way. */
    void remove(int entityId);
}
