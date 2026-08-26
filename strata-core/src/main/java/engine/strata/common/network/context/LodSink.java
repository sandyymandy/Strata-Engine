package engine.strata.common.network.context;

// ===============================================================
// LodSink
// ===============================================================

/**
 * Where a coarse section goes once it has arrived.
 *
 * <p>Declared here so a clientbound packet can hand one over without naming the renderer:
 * coarse terrain is owned by {@code client.render.lod}, which {@code common} may not
 * mention at all. The view implements this; the packet knows only the two calls.
 */
public interface LodSink {

    void acceptSection(int level, int x, int y, int z, short[] voxels);

    /**
     * An all-air section, which is an answer rather than a silence: a sink told nothing
     * would go on waiting for it, and above the surface that is most of a ring.
     */
    void acceptEmptySection(int level, int x, int y, int z);
}
