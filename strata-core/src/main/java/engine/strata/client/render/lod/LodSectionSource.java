package engine.strata.client.render.lod;

// ===============================================================
// LodSectionSource
// ===============================================================

/**
 * Where coarse sections are asked for.
 *
 * <p>The LOD manager knows which sections it wants and nothing at all about how they
 * are obtained. That used to be a generator it called directly, which meant the view
 * held a copy of the world's terrain rules and was correct only while the server's
 * were the same rules; today it is a request travelling to whoever owns the world.
 * The distinction this interface preserves is the one worth keeping: what to draw is
 * the view's question, and what is there is not.
 *
 * <p>An implementation returns nothing, because there is nothing to return yet. The
 * answer arrives later through {@code LodManager.acceptSection} or
 * {@code acceptEmptySection}, which is what makes the whole path asynchronous.
 *
 * <p>Called from the LOD build worker, so an implementation must be safe off the tick.
 */
@FunctionalInterface
public interface LodSectionSource {

    /**
     * Asks for a coarse section's voxels.
     *
     * @param level the detail level.
     * @param x     section X in that level's grid.
     * @param y     section Y in that level's grid.
     * @param z     section Z in that level's grid.
     */
    void request(int level, int x, int y, int z);
}
