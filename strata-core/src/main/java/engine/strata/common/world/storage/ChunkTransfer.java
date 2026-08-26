package engine.strata.common.world.storage;

import engine.strata.api.registry.RegistryRemap;
import engine.strata.api.registry.RegistrySnapshot;
import engine.strata.common.world.block.BlockStates;
import engine.strata.common.world.block.PlaceholderStates;
import engine.strata.common.world.chunk.Chunk;
import engine.strata.common.world.chunk.ChunkSnapshot;

// ===============================================================
// ChunkTransfer
// ===============================================================

/**
 * Encodes a chunk for sending and applies one that has arrived.
 *
 * <p>The bytes are the save format's, produced by the same {@link ChunkCodec} that
 * writes region files. That is worth more than the bytes it saves: the format is
 * already versioned, already migratable and already tested against real worlds, and a
 * chunk that has travelled is by construction a chunk that could be saved. Two
 * encodings of the same thing would have drifted the first time one of them changed.
 *
 * <p>This exists because the codec is package-private, and should stay that way: the
 * two operations a sender and a receiver need are narrower than the codec's surface,
 * and naming them here keeps the region format's internals inside the package that
 * owns them.
 */
public final class ChunkTransfer {

    /**
     * The identity remap.
     *
     * <p>A chunk read from disk may have been written against a different id space,
     * which is what the remap exists for. A chunk that has just crossed a connection
     * has not: both ends are the same process today, and once they are not, the id
     * space is agreed in the handshake and a mismatch fails the connection rather
     * than being translated per chunk.
     */
    private static RegistryRemap live;

    private ChunkTransfer() {
    }

    /**
     * Encodes a chunk's contents.
     *
     * @param chunk the chunk to send.
     * @return the payload bytes.
     */
    public static byte[] encode(Chunk chunk) {
        if (chunk == null) {
            throw new IllegalArgumentException(
                    "Cannot encode a chunk that is not there");
        }
        return ChunkCodec.encode(chunk.capture());
    }

    /**
     * Applies an arrived payload to a chunk.
     *
     * @param chunk   the chunk to fill, at the position the payload was encoded for.
     * @param payload the bytes from the sender.
     */
    public static void apply(Chunk chunk, byte[] payload) {
        if (chunk == null || payload == null || payload.length == 0) {
            throw new IllegalArgumentException(
                    "A chunk and its payload are both required");
        }
        ChunkSnapshot snapshot = ChunkCodec.decode(
                chunk.getChunkX(), chunk.getChunkY(), chunk.getChunkZ(), payload, identity());
        chunk.restore(snapshot);
    }

    private static synchronized RegistryRemap identity() {
        if (live == null) {
            RegistrySnapshot states = BlockStates.snapshot();
            live = states.remapTo(states, PlaceholderStates::idFor);
        }
        return live;
    }
}
