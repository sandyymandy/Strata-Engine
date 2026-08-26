package engine.strata.client.render.lod;

import engine.strata.common.world.chunk.SectionPos;

import java.util.HashSet;
import java.util.Set;
import java.util.function.IntConsumer;

// ===============================================================
// LodRenderer
// ===============================================================

/**
 * Owns the LOD octree ({@link NodeManager}) and drives its coarsest-level roots as
 * the camera moves &mdash; the render-distance tracker of the Voxy design's Section
 * 3.1. Each frame it reconciles the set of level-{@link SectionPos#MAX_LEVEL} top
 * nodes that should surround the camera against those currently resident, inserting
 * the newly-in-range roots and removing (with their whole subtrees) the ones that
 * fell out of range.
 *
 * <p>Because a top node spans {@code 32 · 2^MAX_LEVEL} blocks (512 at
 * {@code MAX_LEVEL == 4}), a small root radius already reaches far past the
 * full-detail chunk render distance &mdash; which is the point of LOD: the coarse
 * roots blanket the horizon cheaply and the GPU traversal refines only what covers
 * enough screen. The roots are held in a spherical volume so distance falls off
 * evenly on all three axes.
 *
 * <p>This class is the CPU spine of the LOD renderer and is deliberately free of
 * any GPU dependency, so the root logic is unit-testable in isolation. The per-frame
 * GPU cycle it will feed &mdash; upload the node mirror, seed the traversal with
 * {@link #forEachRootNode}, and drain the read-back build requests back into
 * {@link NodeManager} &mdash; is wired during on-device bring-up. Single-threaded
 * (the render/update thread), not synchronized.
 */
public final class LodRenderer {

    /** World-space edge length in blocks of a top-level (level {@link SectionPos#MAX_LEVEL}) section. */
    public static final int ROOT_SPAN_BLOCKS = SectionPos.SIZE << SectionPos.MAX_LEVEL;

    private final NodeManager nodeManager;

    /** Radius, in top-node units, of the spherical root volume around the camera. */
    private int rootRadius;

    /** Packed section ids of the roots currently resident, for cheap frame-to-frame diffing. */
    private Set<Long> currentRoots = new HashSet<>();

    // ===============================================================
    // Construction
    // ===============================================================

    /**
     * @param initialNodeCapacity the node store's initial capacity (it grows as needed).
     * @param rootRadius          the initial spherical root radius in top-node units.
     */
    public LodRenderer(int initialNodeCapacity, int rootRadius) {
        if (rootRadius < 0) {
            throw new IllegalArgumentException("Root radius must be non-negative: " + rootRadius);
        }
        this.nodeManager = new NodeManager(initialNodeCapacity);
        this.rootRadius = rootRadius;
    }

    // ===============================================================
    // Root Tracking
    // ===============================================================

    /**
     * Reconciles the resident top-node set with the roots that should surround a
     * world-space camera position, inserting the newly in-range roots and removing
     * (with their subtrees) those now out of range. Idempotent when the camera has
     * not crossed a top-node boundary.
     *
     * @param camX world-space camera X.
     * @param camY world-space camera Y.
     * @param camZ world-space camera Z.
     */
    public void updateRoots(double camX, double camY, double camZ) {
        int cx = Math.floorDiv((int) Math.floor(camX), ROOT_SPAN_BLOCKS);
        int cy = Math.floorDiv((int) Math.floor(camY), ROOT_SPAN_BLOCKS);
        int cz = Math.floorDiv((int) Math.floor(camZ), ROOT_SPAN_BLOCKS);
        int r = rootRadius;

        Set<Long> desired = new HashSet<>();
        for (int y = cy - r; y <= cy + r; y++) {
            for (int z = cz - r; z <= cz + r; z++) {
                for (int x = cx - r; x <= cx + r; x++) {
                    int dx = x - cx;
                    int dy = y - cy;
                    int dz = z - cz;
                    if (dx * dx + dy * dy + dz * dz <= r * r) {
                        desired.add(SectionPos.pack(SectionPos.MAX_LEVEL, x, y, z));
                    }
                }
            }
        }

        for (long key : desired) {
            if (!currentRoots.contains(key)) {
                nodeManager.insertTopNode(SectionPos.fromLong(key));
            }
        }
        for (long key : currentRoots) {
            if (!desired.contains(key)) {
                nodeManager.removeTopNode(SectionPos.fromLong(key));
            }
        }
        currentRoots = desired;
    }

    /**
     * Sets the spherical root radius in top-node units. Takes effect on the next
     * {@link #updateRoots}.
     *
     * @param rootRadius the new radius, {@code >= 0}.
     */
    public void setRootRadius(int rootRadius) {
        if (rootRadius < 0) {
            throw new IllegalArgumentException("Root radius must be non-negative: " + rootRadius);
        }
        this.rootRadius = rootRadius;
    }

    // ===============================================================
    // Access
    // ===============================================================

    /** @return the owned octree. */
    public NodeManager nodeManager() {
        return nodeManager;
    }

    /** @return the number of resident top-level roots. */
    public int rootCount() {
        return currentRoots.size();
    }

    /** @return the current spherical root radius in top-node units. */
    public int rootRadius() {
        return rootRadius;
    }

    /**
     * Visits every resident root's node id, e.g. to seed the GPU traversal's first
     * frontier.
     *
     * @param consumer receives each root node id.
     */
    public void forEachRootNode(IntConsumer consumer) {
        nodeManager.forEachTopNode(consumer);
    }
}
