package engine.strata.client.render.entity;

import java.util.List;

// ===============================================================
// EntityRenderView
// ===============================================================

/**
 * Where the entity stage gets its entities from.
 *
 * <p>An interface rather than a direct reach into the world, for two reasons
 * that happen to want the same thing.
 *
 * <p>The first is the boundary. {@code SimulationBoundaryTest} forbids
 * {@code common.world}, {@code common.entity} and {@code server} from naming
 * anything under {@code engine.strata.client}, because those packages must run
 * on a headless server. The dependency can therefore only point this way: the
 * renderer reaches for the world through a contract it owns, and the world never
 * learns the renderer exists.
 *
 * <p>The second is that it makes the stage testable. Everything the renderer
 * decides &mdash; which entities are drawn, where, and whether the local player
 * is among them &mdash; is a question about a list of positions, not about a
 * GPU. A test supplies a handful of {@link EntitySnapshot}s and asserts on what
 * comes back, with no window open, which is the same split that made
 * {@code TextEditor}, {@code Flow} and {@code TickMonitor} checkable.
 */
@FunctionalInterface
public interface EntityRenderView {

    /**
     * Takes a view of every entity worth drawing this frame, at the given
     * interpolation factor.
     *
     * <p>Implementations resolve each entity's interpolated position here, so
     * that a remote player interpolating between authoritative updates and a
     * local player interpolating between ticks both arrive as plain numbers.
     * Entities with no model resolved yet are simply absent rather than
     * represented by a placeholder.
     *
     * @param partialTicks progress through the current tick, in {@code [0,1]};
     *                     the same factor the camera is updated with, so the
     *                     world and the things in it are drawn at one moment.
     * @return the entities to consider, in any order.
     */
    List<EntitySnapshot> snapshot(float partialTicks);
}
