package engine.strata.common.world.block.data;

import engine.strata.api.data.DataCodec;
import engine.strata.api.data.DataContainer;
import engine.strata.api.registry.Identifier;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

// ===============================================================
// ChunkBlockData
// ===============================================================

/**
 * Every {@link BlockDataChannel} a chunk currently has, keyed by channel identifier.
 *
 * <p>Channels are allocated on first use rather than up front. A chunk of plain
 * terrain &mdash; which is nearly all of them &mdash; holds no channels and costs
 * one null field, and a chunk with a single chest allocates exactly one channel
 * holding exactly one row.
 *
 * <p>Keyed by {@link Identifier} rather than by a numeric id on purpose. Channel
 * names reach disk, and a numeric key would need its own snapshot and remap to stay
 * stable across an addon change, whereas an identifier means the same thing in every
 * build. There are a handful of channels per chunk at most, so the map lookup is not
 * on any path where the difference would show.
 *
 * <p>Not thread-safe, and owned by its chunk.
 */
public final class ChunkBlockData {

    private final Map<Identifier, BlockDataChannel> channels = new LinkedHashMap<>();

    // ===============================================================
    // Access
    // ===============================================================

    /**
     * @param channel the channel identifier.
     * @return that channel, or {@code null} if this chunk has never used it.
     */
    public BlockDataChannel get(Identifier channel) {
        return channels.get(channel);
    }

    /**
     * Returns a channel, allocating it on first use.
     *
     * @param channel the channel identifier.
     * @return the live channel.
     */
    public BlockDataChannel getOrCreate(Identifier channel) {
        return channels.computeIfAbsent(channel, id -> new BlockDataChannel());
    }

    /**
     * @param channel the channel identifier.
     * @param packed  a packed local position.
     * @return the data stored there, or {@code null} if the channel or the entry is
     *         absent. The read path, and deliberately allocation-free on a miss.
     */
    public DataContainer get(Identifier channel, int packed) {
        BlockDataChannel found = channels.get(channel);
        return found == null ? null : found.get(packed);
    }

    /**
     * Removes every channel's entry at a position.
     *
     * <p>Called when a block is broken: data belonging to a block that is no longer
     * there would otherwise be inherited by whatever is placed next, and would keep
     * being written to disk forever.
     *
     * @param packed a packed local position.
     * @return {@code true} if anything was removed.
     */
    public boolean removeAt(int packed) {
        boolean removed = false;
        for (BlockDataChannel channel : channels.values()) {
            removed |= channel.remove(packed);
        }
        return removed;
    }

    /** Drops channels that have become empty, so an emptied chunk stops paying for them. */
    public void prune() {
        channels.entrySet().removeIf(entry -> entry.getValue().isEmpty());
    }

    /** @return the identifiers of every channel currently allocated. */
    public Set<Identifier> channelIds() {
        return Collections.unmodifiableSet(channels.keySet());
    }

    /** @return {@code true} if no channel holds anything. */
    public boolean isEmpty() {
        for (BlockDataChannel channel : channels.values()) {
            if (!channel.isEmpty()) {
                return false;
            }
        }
        return true;
    }

    /** @return how many blocks hold data across every channel. */
    public int totalEntries() {
        int total = 0;
        for (BlockDataChannel channel : channels.values()) {
            total += channel.size();
        }
        return total;
    }

    // ===============================================================
    // Serialisation
    // ===============================================================

    /**
     * The stored shape of the channel map. See {@link BlockDataChannel}'s equivalent for
     * why the stamp goes in before it is needed rather than when it is.
     */
    private static final int SHAPE_VERSION = 1;

    /**
     * Every non-empty channel, keyed by identifier.
     *
     * <p>A channel whose identifier this build does not recognise is restored anyway. The
     * addon that owned it may simply not be installed right now, and discarding its data
     * would destroy the contents of every container it ever placed — the same commitment
     * the block-state placeholders make for the blocks themselves.
     */
    public static final DataCodec<ChunkBlockData> CODEC = DataCodec.of(
            SHAPE_VERSION,
            ChunkBlockData::write,
            ChunkBlockData::read);

    private static void write(ChunkBlockData data, DataContainer out) {
        for (Map.Entry<Identifier, BlockDataChannel> entry : data.channels.entrySet()) {
            if (entry.getValue().isEmpty()) {
                continue;
            }
            out.putCompound(entry.getKey().toString(),
                    BlockDataChannel.CODEC.toContainer(entry.getValue()));
        }
    }

    private static ChunkBlockData read(DataContainer data) {
        ChunkBlockData restored = new ChunkBlockData();
        for (String key : data.keys()) {
            /*
             * Every key here is a channel identifier except the codec version stamp, which
             * shares the container. This is the shape that has to skip it: the field names
             * are open-ended, so there is nothing to distinguish bookkeeping by name, and
             * Identifier.of would throw on it.
             */
            if (DataContainer.isReserved(key)) {
                continue;
            }
            restored.channels.put(Identifier.of(key),
                    BlockDataChannel.CODEC.decode(data.getCompound(key)));
        }
        return restored;
    }

    @Override
    public String toString() {
        return "ChunkBlockData[" + channels.size() + " channels, " + totalEntries() + " entries]";
    }
}
