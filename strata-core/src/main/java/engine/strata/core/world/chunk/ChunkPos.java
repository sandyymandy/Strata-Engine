package engine.strata.core.world.chunk;

// ===============================================================
// ChunkPos
// ===============================================================

/**
 * An immutable chunk coordinate pair used as a map key and work-queue item
 * across the generation, meshing, and rendering systems.
 *
 * <p>Implemented as a record so equality and hashing come for free and remain
 * consistent everywhere the position is used as a key.
 *
 * @param x the chunk X coordinate.
 * @param z the chunk Z coordinate.
 */
public record ChunkPos(int x, int z) {

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof ChunkPos)) return false;
        ChunkPos c = (ChunkPos) o;
        return x == c.x && z == c.z;
    }

    @Override
    public String toString() {
        return String.format("ChunkPos[%d, %d]", x, z);
    }
}