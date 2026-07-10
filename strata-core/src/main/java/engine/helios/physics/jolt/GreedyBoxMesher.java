package engine.helios.physics.jolt;

import java.util.ArrayList;
import java.util.List;

// ===============================================================
// GreedyBoxMesher
// ===============================================================

/**
 * Merges the solid cells of a cubic block grid into a minimal set of axis-aligned
 * boxes, grouped so that every box contains cells of a single
 * {@link PhysicsMaterialType}.
 *
 * <p>Handing Jolt one box per solid block is wasteful: a flat 32&times;32 floor is
 * 1024 boxes that behave identically to a single slab. This mesher does for
 * collision what the render greedy mesher does for triangles &mdash; it walks the
 * grid and grows each seed cell into the largest box of like cells it can, first
 * along X, then Y, then Z, marking consumed cells so they are not emitted twice.
 * The result is a handful of large boxes for typical terrain instead of thousands
 * of unit cubes, which shrinks the compound shape and speeds up both build and
 * broad-phase.
 *
 * <p>The algorithm is deterministic and self-contained: it takes an opaque
 * per-cell key (the caller supplies whatever distinguishes "these cells may
 * merge") plus the material for each cell, and returns boxes in grid
 * coordinates. It has no dependency on Jolt or the world, so it can be unit
 * tested and reused. Cells that are empty (key {@code 0}) are skipped.
 *
 * <p>Boxes are reported in {@link Box#material} order of discovery; the caller
 * turns each into a Jolt sub-shape and keeps the parallel material list for the
 * contact listener.
 */
public final class GreedyBoxMesher {

    private GreedyBoxMesher() {
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Box
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * A merged, axis-aligned box in grid-cell coordinates. The box spans cells
     * {@code [minX, maxX] × [minY, maxY] × [minZ, maxZ]} inclusive, so it covers
     * the world-space region {@code [minX, maxX+1) × …} when each cell is a unit
     * cube.
     *
     * @param minX     inclusive minimum cell X.
     * @param minY     inclusive minimum cell Y.
     * @param minZ     inclusive minimum cell Z.
     * @param maxX     inclusive maximum cell X.
     * @param maxY     inclusive maximum cell Y.
     * @param maxZ     inclusive maximum cell Z.
     * @param material the surface material shared by every cell in the box.
     */
    public record Box(int minX, int minY, int minZ,
                      int maxX, int maxY, int maxZ,
                      PhysicsMaterialType material) {

        /** @return the box width in cells along X. */
        public int sizeX() {
            return maxX - minX + 1;
        }

        /** @return the box height in cells along Y. */
        public int sizeY() {
            return maxY - minY + 1;
        }

        /** @return the box depth in cells along Z. */
        public int sizeZ() {
            return maxZ - minZ + 1;
        }
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Merge
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Greedily merges the solid cells of a {@code size³} grid into boxes.
     *
     * <p>Two cells may merge only if their {@code mergeKey} values are equal, so
     * the caller controls the grouping: pass the material ordinal to merge only
     * like-material cells (keeping per-box materials exact), or a constant to
     * merge all solids regardless of material.
     *
     * @param size      the edge length of the cubic grid in cells.
     * @param mergeKey  per-cell merge key indexed {@code [x + size*(y + size*z)]};
     *                  {@code 0} marks an empty cell that is never emitted.
     * @param materials per-cell material indexed the same way; may be
     *                  {@code null} for empty cells.
     * @return the merged boxes covering every non-empty cell exactly once.
     */
    public static List<Box> merge(int size, int[] mergeKey, PhysicsMaterialType[] materials) {
        boolean[] consumed = new boolean[size * size * size];
        List<Box> boxes = new ArrayList<>();

        for (int z = 0; z < size; z++) {
            for (int y = 0; y < size; y++) {
                for (int x = 0; x < size; x++) {
                    int seed = index(size, x, y, z);
                    if (consumed[seed] || mergeKey[seed] == 0) {
                        continue;
                    }

                    int key = mergeKey[seed];

                    /*
                     * Grow along X: extend the run while the next cell shares the
                     * key and is unconsumed.
                     */
                    int maxX = x;
                    while (maxX + 1 < size) {
                        int idx = index(size, maxX + 1, y, z);
                        if (consumed[idx] || mergeKey[idx] != key) {
                            break;
                        }
                        maxX++;
                    }

                    /*
                     * Grow along Y: extend upward while every cell of the
                     * candidate row [x..maxX] at the new Y matches and is free.
                     */
                    int maxY = y;
                    while (maxY + 1 < size) {
                        if (!rowMatches(size, mergeKey, consumed, x, maxX, maxY + 1, z, key)) {
                            break;
                        }
                        maxY++;
                    }

                    /*
                     * Grow along Z: extend in depth while every cell of the
                     * candidate slab [x..maxX] × [y..maxY] at the new Z matches.
                     */
                    int maxZ = z;
                    while (maxZ + 1 < size) {
                        if (!slabMatches(size, mergeKey, consumed, x, maxX, y, maxY, maxZ + 1, key)) {
                            break;
                        }
                        maxZ++;
                    }

                    // Mark the whole merged box consumed.
                    for (int cz = z; cz <= maxZ; cz++) {
                        for (int cy = y; cy <= maxY; cy++) {
                            for (int cx = x; cx <= maxX; cx++) {
                                consumed[index(size, cx, cy, cz)] = true;
                            }
                        }
                    }

                    PhysicsMaterialType material = materials != null ? materials[seed] : null;
                    boxes.add(new Box(x, y, z, maxX, maxY, maxZ, material));
                }
            }
        }

        return boxes;
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Helpers
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Tests whether the row {@code [minX..maxX]} at {@code (y, z)} is entirely
     * unconsumed and matches {@code key}.
     */
    private static boolean rowMatches(int size, int[] mergeKey, boolean[] consumed,
                                      int minX, int maxX, int y, int z, int key) {
        for (int x = minX; x <= maxX; x++) {
            int idx = index(size, x, y, z);
            if (consumed[idx] || mergeKey[idx] != key) {
                return false;
            }
        }
        return true;
    }

    /**
     * Tests whether the slab {@code [minX..maxX] × [minY..maxY]} at {@code z} is
     * entirely unconsumed and matches {@code key}.
     */
    private static boolean slabMatches(int size, int[] mergeKey, boolean[] consumed,
                                       int minX, int maxX, int minY, int maxY, int z, int key) {
        for (int y = minY; y <= maxY; y++) {
            if (!rowMatches(size, mergeKey, consumed, minX, maxX, y, z, key)) {
                return false;
            }
        }
        return true;
    }

    /** Flattens a cell coordinate to an index into the grid arrays. */
    private static int index(int size, int x, int y, int z) {
        return x + size * (y + size * z);
    }
}
