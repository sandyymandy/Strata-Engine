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
}
