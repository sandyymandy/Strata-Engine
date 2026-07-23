package engine.strata.core.world.chunk;

// ===============================================================
// ChunkPos
// ===============================================================

/**
 * An immutable chunk coordinate triplet used as a map key and work-queue item
 * across the generation, meshing, and rendering systems.
 *
 * <p>Following the true-3D chunk refactor a chunk is a standalone
 * {@code 32×32×32} volume addressed on all three axes, so the position carries
 * an explicit {@code y} alongside {@code x} and {@code z}. Implemented as a
 * record so equality and hashing come for free and remain consistent everywhere
 * the position is used as a key.
 *
 * @param x the chunk X coordinate.
 * @param y the chunk Y coordinate.
 * @param z the chunk Z coordinate.
 */
public record ChunkPos(int x, int y, int z) {

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof ChunkPos(int x1, int y1, int z1))) return false;
        return x == x1 && y == y1 && z == z1;
    }

    @Override
    public String toString() {
        return String.format("ChunkPos[%d, %d, %d]", x, y, z);
    }
}
