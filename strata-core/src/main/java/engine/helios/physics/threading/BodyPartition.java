package engine.helios.physics.threading;

import engine.helios.physics.entity.EntityBody;

import java.util.ArrayList;
import java.util.List;

// ===============================================================
// BodyPartition
// ===============================================================

/**
 * Splits a set of {@link EntityBody} objects into spatial partitions for
 * parallel processing.
 *
 * <p>Within a partition, no two bodies can interact with each other (they are
 * spatially separated), so each partition can be integrated by a separate
 * worker thread without synchronisation.
 *
 * <p>Bodies within {@link #BOUNDARY_MARGIN} blocks of a partition boundary are
 * moved to the sequential boundary list and processed on the main thread. This
 * guarantees workers never observe partially-updated state from bodies crossing
 * the partition edge.
 *
 * <p><b>Current scheme:</b> 1-D partition along the X axis into
 * {@code workerCount} equal-width strips. In Phase H this can be extended to
 * a full 3-D oct-tree partition if the entity count grows large enough to
 * saturate the simple scheme.
 */
public final class BodyPartition {

    /** Extra margin around partition edges; bodies here go to the boundary list. */
    private static final double BOUNDARY_MARGIN = 2.0;

    private final int partitionCount;
    private final List<List<EntityBody>> partitions;
    private final List<EntityBody> boundary;

    // ═══════════════════════════════════════════════════════════════════════
    // Construction
    // ═══════════════════════════════════════════════════════════════════════

    public BodyPartition(int partitionCount) {
        this.partitionCount = partitionCount;
        this.partitions = new ArrayList<>(partitionCount);
        for (int i = 0; i < partitionCount; i++) {
            partitions.add(new ArrayList<>());
        }
        this.boundary = new ArrayList<>();
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Partitioning
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Assigns each body to a partition based on its X position. Bodies near
     * a partition edge go to the boundary list.
     *
     * @param bodies   all entity bodies to partition.
     * @param worldMinX the minimum X extent of the active simulation region.
     * @param worldMaxX the maximum X extent.
     */
    public void assign(List<EntityBody> bodies, double worldMinX, double worldMaxX) {
        for (List<EntityBody> p : partitions) p.clear();
        boundary.clear();

        double range = Math.max(1.0, worldMaxX - worldMinX);
        double width = range / partitionCount;

        for (EntityBody body : bodies) {
            double x = body.getPosX();
            double relX = x - worldMinX;
            int slot = Math.max(0, Math.min(partitionCount - 1, (int)(relX / width)));

            double slotMin = worldMinX + slot * width;
            double slotMax = slotMin + width;
            boolean nearBoundary = (x - slotMin < BOUNDARY_MARGIN)
                                || (slotMax - x < BOUNDARY_MARGIN);

            if (nearBoundary || partitionCount <= 1) {
                boundary.add(body);
            } else {
                partitions.get(slot).add(body);
            }
        }
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Accessors
    // ═══════════════════════════════════════════════════════════════════════

    /** @return the partition at index {@code i} (bodies for worker i). */
    public List<EntityBody> getPartition(int i) {
        return partitions.get(i);
    }

    /** @return bodies near partition boundaries — processed sequentially. */
    public List<EntityBody> getBoundary() {
        return boundary;
    }

    /** @return number of partitions. */
    public int count() {
        return partitionCount;
    }
}
