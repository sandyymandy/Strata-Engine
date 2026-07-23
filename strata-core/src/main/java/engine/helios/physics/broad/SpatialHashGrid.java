package engine.helios.physics.broad;

import engine.helios.physics.dynamic.DynamicBody;
import engine.helios.physics.entity.EntityBody;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

// ===============================================================
// SpatialHashGrid
// ===============================================================

/**
 * A uniform spatial hash grid for the physics broad phase.
 *
 * <p>Bodies are hashed into grid cells of {@link #CELL_SIZE} blocks. Two
 * bodies sharing at least one cell are candidate pairs for the narrow phase.
 * Pairs are accumulated in a {@link CandidatePairBuffer} and processed by
 * the narrow-phase solver (Phase F, dynamic bodies) and the entity-vs-dynamic
 * contact check (Phase D).
 *
 * <p>The grid is rebuilt from scratch each tick — no incremental update.
 * Rebuilding is cheap: the hash map is cleared and re-populated in O(N)
 * where N is the number of bodies.
 */
public final class SpatialHashGrid {

    // ═══════════════════════════════════════════════════════════════════════
    // Constants
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Grid cell edge length in blocks. Bodies larger than this should use a
     * larger cell size; this default fits the largest standard entity (height
     * 2 blocks) with headroom for fast movers within one step.
     */
    public static final double CELL_SIZE = 4.0;

    // ═══════════════════════════════════════════════════════════════════════
    // State
    // ═══════════════════════════════════════════════════════════════════════

    /** Cell key → list of body indices for entity bodies. */
    private final Map<Long, List<Integer>> entityCells = new HashMap<>();

    /** Cell key → list of body indices for dynamic bodies. */
    private final Map<Long, List<Integer>> dynamicCells = new HashMap<>();

    // ═══════════════════════════════════════════════════════════════════════
    // Build
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Clears the grid and inserts all entity bodies. Call once per tick at the
     * start of the broad phase before any pair queries.
     *
     * @param bodies the live entity bodies (read-only; must not be mutated during build).
     */
    public void buildEntities(List<EntityBody> bodies) {
        entityCells.clear();
        for (int i = 0; i < bodies.size(); i++) {
            EntityBody b = bodies.get(i);
            insertAABB(entityCells, i,
                    b.getPosX() - b.getHalfW(), b.getPosY(), b.getPosZ() - b.getHalfD(),
                    b.getPosX() + b.getHalfW(), b.getPosY() + b.getHeight(), b.getPosZ() + b.getHalfD());
        }
    }

    /**
     * Clears the dynamic grid and inserts all dynamic bodies.
     *
     * @param bodies the live dynamic bodies.
     */
    public void buildDynamic(List<DynamicBody> bodies) {
        dynamicCells.clear();
        for (int i = 0; i < bodies.size(); i++) {
            DynamicBody b = bodies.get(i);
            double px = b.getPosition().getX(), py = b.getPosition().getY(), pz = b.getPosition().getZ();
            insertAABB(dynamicCells, i,
                    px - b.getHalfW(), py - b.getHalfH(), pz - b.getHalfD(),
                    px + b.getHalfW(), py + b.getHalfH(), pz + b.getHalfD());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Pair queries
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Emits (entityIndex, dynamicIndex) candidate pairs into {@code buffer}
     * for any entity and dynamic body that share a grid cell.
     *
     * @param entityBodies  the entity body list (for AABB bounds re-check).
     * @param dynamicBodies the dynamic body list.
     * @param buffer        the pair buffer to populate.
     */
    public void queryEntityVsDynamic(List<EntityBody> entityBodies,
                                     List<DynamicBody> dynamicBodies,
                                     CandidatePairBuffer buffer) {
        for (Map.Entry<Long, List<Integer>> entry : entityCells.entrySet()) {
            List<Integer> dynInCell = dynamicCells.get(entry.getKey());
            if (dynInCell == null) continue;
            for (int ei : entry.getValue()) {
                for (int di : dynInCell) {
                    buffer.add(ei, di);
                }
            }
        }
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Internal
    // ═══════════════════════════════════════════════════════════════════════

    private void insertAABB(Map<Long, List<Integer>> cells, int index,
                            double minX, double minY, double minZ,
                            double maxX, double maxY, double maxZ) {
        int x0 = cellCoord(minX), x1 = cellCoord(maxX);
        int y0 = cellCoord(minY), y1 = cellCoord(maxY);
        int z0 = cellCoord(minZ), z1 = cellCoord(maxZ);
        for (int x = x0; x <= x1; x++) {
            for (int y = y0; y <= y1; y++) {
                for (int z = z0; z <= z1; z++) {
                    cells.computeIfAbsent(cellKey(x, y, z), k -> new ArrayList<>()).add(index);
                }
            }
        }
    }

    private static int cellCoord(double world) {
        return (int) Math.floor(world / CELL_SIZE);
    }

    private static long cellKey(int x, int y, int z) {
        return ((long)(x & 0x1FFFFF)) | (((long)(y & 0x1FFFFF)) << 21) | (((long)(z & 0x1FFFFF)) << 42);
    }
}
