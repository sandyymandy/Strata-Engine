package engine.strata.common.world.storage;

import engine.strata.common.util.CoreLogger;
import org.apache.logging.log4j.Logger;

import java.io.Closeable;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.BitSet;

// ===============================================================
// RegionFile
// ===============================================================

/**
 * One {@code 16 x 16 x 16}-chunk region on disk: a versioned file header, a fixed
 * table of 4096 chunk entries, and sector-allocated payloads.
 *
 * <pre>
 * sector 0          file header  magic, version, region coordinate
 * sectors 1 to 8    entry table  4096 x 8 bytes
 * sectors 9 and up  payloads     4 KiB each
 *
 * entry (8 bytes)   uint32 sectorOffset | uint24 byteLength | uint8 flags
 *                   flags: bit0 present, bit1 uniform, bits 2-3 codec id
 * </pre>
 *
 * <p><strong>Uniform chunks cost nothing.</strong> When bit1 is set the payload is
 * absent entirely and the {@code sectorOffset} field carries the single global
 * state id instead. Since most of an unbounded vertical world is air, the majority
 * of entries in a typical region are exactly this: eight bytes, no sector, no
 * compression pass. That is the dominant win of the whole format, and the reason a
 * 3D region scheme is affordable at all.
 *
 * <h2>Crash safety</h2>
 *
 * <p>Writes are copy-on-write. A payload is always placed in <em>free</em> sectors,
 * flushed, and only then committed by overwriting the chunk's eight-byte entry;
 * the sectors it previously occupied are released afterwards. A crash before the
 * entry write leaves the old payload perfectly intact, and a crash after it leaves
 * the new one; there is no window in which a chunk is half-written.
 *
 * <p>Rewriting a payload in place when the new one happens to fit would be faster,
 * and is the obvious thing to do, but it reopens exactly the window this design
 * exists to close: a crash midway through overwriting a live payload corrupts a
 * chunk that was previously fine. Whole-file temp-and-rename is the other obvious
 * answer and is worse still here &mdash; it would copy a multi-megabyte region for
 * every chunk saved. Copy-on-write within the file buys the guarantee for some
 * sector churn, which the free list reclaims immediately.
 *
 * <p>Every method is synchronised: chunks are read on the generation thread and
 * written on the save thread, and both reach the same file.
 */
final class RegionFile implements Closeable {

    private static final Logger LOG = CoreLogger.get(RegionFile.class);

    /** Leading magic, {@code "STRR"}. */
    private static final int MAGIC = 0x53545252;

    /** Bytes per sector. Payload lengths round up to this. */
    static final int SECTOR_BYTES = 4096;

    /** Bytes per chunk entry in the table. */
    private static final int ENTRY_BYTES = 8;

    /** The entry table, {@code 4096 x 8} bytes. */
    private static final int TABLE_BYTES = RegionPos.CHUNK_COUNT * ENTRY_BYTES;

    /** Sector 0 holds the file header; the table follows. */
    private static final int TABLE_START_SECTOR = 1;

    private static final int TABLE_SECTORS = TABLE_BYTES / SECTOR_BYTES;

    /** First sector available to payloads. */
    private static final int DATA_START_SECTOR = TABLE_START_SECTOR + TABLE_SECTORS;

    private static final int FLAG_PRESENT = 0x01;
    private static final int FLAG_UNIFORM = 0x02;
    private static final int CODEC_SHIFT = 2;

    private final RegionPos pos;
    private final Path path;
    private final FileChannel channel;

    /** Per entry: the payload's first sector, or the state id while uniform. */
    private final int[] entryOffset = new int[RegionPos.CHUNK_COUNT];

    /** Per entry: the stored payload length in bytes, or {@code 0} while uniform or absent. */
    private final int[] entryLength = new int[RegionPos.CHUNK_COUNT];

    private final byte[] entryFlags = new byte[RegionPos.CHUNK_COUNT];

    /** Which sectors are occupied. The header and table sectors are permanently set. */
    private final BitSet usedSectors = new BitSet();

    private RegionFile(RegionPos pos, Path path, FileChannel channel) {
        this.pos = pos;
        this.path = path;
        this.channel = channel;
    }

    // ===============================================================
    // Opening
    // ===============================================================

    /**
     * Opens a region file, creating and initialising it if absent.
     *
     * @param directory the region directory.
     * @param pos       the region coordinate.
     * @return the open file.
     * @throws IOException if the file cannot be opened, created or read.
     */
    static RegionFile open(Path directory, RegionPos pos) throws IOException {
        Files.createDirectories(directory);
        Path path = directory.resolve(pos.fileName());

        FileChannel channel = FileChannel.open(path,
                StandardOpenOption.READ, StandardOpenOption.WRITE, StandardOpenOption.CREATE);

        RegionFile region = new RegionFile(pos, path, channel);
        try {
            region.usedSectors.set(0, DATA_START_SECTOR);
            if (channel.size() == 0) {
                region.initialise();
            } else {
                region.readHeader();
            }
        } catch (IOException | RuntimeException failure) {
            channel.close();
            throw failure;
        }
        return region;
    }

    private void initialise() throws IOException {
        ByteBuffer header = ByteBuffer.allocate(SECTOR_BYTES);
        header.putInt(MAGIC);
        header.putInt(SaveVersion.REGION.current());
        header.putInt(pos.x());
        header.putInt(pos.y());
        header.putInt(pos.z());
        header.rewind();
        writeFully(header, 0L);

        /* An all-zero table means every entry absent, which is exactly right. */
        writeFully(ByteBuffer.allocate(TABLE_BYTES), (long) TABLE_START_SECTOR * SECTOR_BYTES);
        channel.force(true);

        LOG.debug("Created {} at {}", pos, path);
    }

    private void readHeader() throws IOException {
        ByteBuffer header = ByteBuffer.allocate(SECTOR_BYTES);
        readFully(header, 0L, "file header");
        header.rewind();

        int magic = header.getInt();
        if (magic != MAGIC) {
            throw new IOException(
                    path + " is not a region file (magic 0x"
                    + Integer.toHexString(magic) + ")");
        }
        SaveVersion.REGION.require(header.getInt());

        int storedX = header.getInt();
        int storedY = header.getInt();
        int storedZ = header.getInt();
        if (storedX != pos.x() || storedY != pos.y() || storedZ != pos.z()) {
            throw new IOException(
                    path + " holds region [" + storedX + ", " + storedY
                    + ", " + storedZ + "] but its name says " + pos + "; it has been renamed or "
                    + "copied from another world");
        }

        ByteBuffer table = ByteBuffer.allocate(TABLE_BYTES);
        readFully(table, (long) TABLE_START_SECTOR * SECTOR_BYTES, "entry table");
        table.rewind();

        int fileSectors = (int) ((channel.size() + SECTOR_BYTES - 1) / SECTOR_BYTES);
        for (int index = 0; index < RegionPos.CHUNK_COUNT; index++) {
            int offset = table.getInt();
            int length = ((table.get() & 0xFF) << 16) | ((table.get() & 0xFF) << 8)
                    | (table.get() & 0xFF);
            int flags = table.get() & 0xFF;

            entryOffset[index] = offset;
            entryLength[index] = length;
            entryFlags[index] = (byte) flags;

            if ((flags & FLAG_PRESENT) == 0 || (flags & FLAG_UNIFORM) != 0) {
                continue;
            }

            int sectors = sectorsFor(length);
            if (offset < DATA_START_SECTOR || length <= 0 || offset + sectors > fileSectors) {
                /*
                 * A torn entry from a crash that beat the header commit, or an
                 * externally damaged file. Dropping the entry loses that one chunk,
                 * which regenerates; trusting it would read arbitrary bytes as a
                 * payload and could hand a bogus length to the allocator.
                 */
                LOG.warn("{} entry {} points at sectors {} to {} outside "
                                + "the file; dropping it and regenerating that chunk",
                        pos, index, offset, offset + sectors);
                entryFlags[index] = 0;
                entryOffset[index] = 0;
                entryLength[index] = 0;
                continue;
            }
            usedSectors.set(offset, offset + sectors);
        }
    }

    // ===============================================================
    // Reading
    // ===============================================================

    /**
     * @param index the entry index from {@link RegionPos#chunkIndex}.
     * @return {@code true} if this region holds that chunk.
     */
    synchronized boolean contains(int index) {
        return (entryFlags[index] & FLAG_PRESENT) != 0;
    }

    /**
     * @param index the entry index.
     * @return {@code true} if the chunk is stored as a single state with no payload.
     */
    synchronized boolean isUniform(int index) {
        return (entryFlags[index] & (FLAG_PRESENT | FLAG_UNIFORM))
                == (FLAG_PRESENT | FLAG_UNIFORM);
    }

    /**
     * @param index the entry index of a uniform chunk.
     * @return the global state id every voxel holds.
     */
    synchronized int uniformStateId(int index) {
        return entryOffset[index];
    }

    /**
     * Reads and decompresses a chunk payload.
     *
     * @param index the entry index.
     * @return the uncompressed payload, or {@code null} if the chunk is absent or
     *         uniform (in which case there is no payload to read).
     * @throws IOException if the sectors cannot be read.
     */
    synchronized byte[] readPayload(int index) throws IOException {
        if (!contains(index) || isUniform(index)) {
            return null;
        }

        int length = entryLength[index];
        ByteBuffer stored = ByteBuffer.allocate(length);
        readFully(stored, (long) entryOffset[index] * SECTOR_BYTES, "chunk payload");

        PayloadCodec codec = PayloadCodec.byId((entryFlags[index] >> CODEC_SHIFT)
                & PayloadCodec.ID_MASK);
        return codec.decompress(stored.array());
    }

    // ===============================================================
    // Writing
    // ===============================================================

    /**
     * Stores a uniform chunk: the state id goes into the entry and no sector is
     * consumed.
     *
     * @param index   the entry index.
     * @param stateId the global state id every voxel holds.
     * @throws IOException if the entry cannot be committed.
     */
    synchronized void writeUniform(int index, int stateId) throws IOException {
        int previousOffset = entryOffset[index];
        int previousLength = entryLength[index];
        boolean hadPayload = contains(index) && !isUniform(index);

        commitEntry(index, stateId, 0, FLAG_PRESENT | FLAG_UNIFORM);

        if (hadPayload) {
            releaseSectors(previousOffset, previousLength);
        }
    }

    /**
     * Stores a chunk payload, compressing it and placing it in free sectors.
     *
     * @param index the entry index.
     * @param raw   the uncompressed payload.
     * @throws IOException if the payload or entry cannot be written.
     */
    synchronized void writePayload(int index, byte[] raw) throws IOException {
        PayloadCodec.Compressed compressed = PayloadCodec.compress(raw);
        byte[] stored = compressed.data();

        if (stored.length > 0xFFFFFF) {
            throw new IOException(
                    pos + " entry " + index + " compresses to "
                    + stored.length + " bytes, past the 16 MiB an entry can address");
        }

        int previousOffset = entryOffset[index];
        int previousLength = entryLength[index];
        boolean hadPayload = contains(index) && !isUniform(index);

        /*
         * Allocate before releasing the previous run, so the new payload can never
         * be placed over the old one. That is what makes the write recoverable: until
         * the entry is committed below, the file still describes the previous
         * payload and it is still there to be read.
         */
        int sectors = sectorsFor(stored.length);
        int offset = allocateSectors(sectors);

        ByteBuffer padded = ByteBuffer.allocate(sectors * SECTOR_BYTES);
        padded.put(stored);
        padded.rewind();
        writeFully(padded, (long) offset * SECTOR_BYTES);

        /* Durable before the entry points at it, or a crash could commit a hole. */
        channel.force(true);

        commitEntry(index, offset, stored.length,
                FLAG_PRESENT | (compressed.codec().id() << CODEC_SHIFT));

        if (hadPayload) {
            releaseSectors(previousOffset, previousLength);
        }
    }

    /**
     * Removes a chunk from this region, releasing its sectors.
     *
     * @param index the entry index.
     * @throws IOException if the entry cannot be committed.
     */
    synchronized void remove(int index) throws IOException {
        if (!contains(index)) {
            return;
        }
        int previousOffset = entryOffset[index];
        int previousLength = entryLength[index];
        boolean hadPayload = !isUniform(index);

        commitEntry(index, 0, 0, 0);

        if (hadPayload) {
            releaseSectors(previousOffset, previousLength);
        }
    }

    /**
     * Writes one eight-byte entry and flushes it.
     *
     * <p>The commit point of every write. An entry never straddles a sector, so the
     * update either lands or does not; there is no partially-updated entry.
     */
    private void commitEntry(int index, int offset, int length, int flags) throws IOException {
        ByteBuffer entry = ByteBuffer.allocate(ENTRY_BYTES);
        entry.putInt(offset);
        entry.put((byte) (length >> 16));
        entry.put((byte) (length >> 8));
        entry.put((byte) length);
        entry.put((byte) flags);
        entry.rewind();

        writeFully(entry, (long) TABLE_START_SECTOR * SECTOR_BYTES + (long) index * ENTRY_BYTES);
        channel.force(false);

        entryOffset[index] = offset;
        entryLength[index] = length;
        entryFlags[index] = (byte) flags;
    }

    // ===============================================================
    // Sector Allocation
    // ===============================================================

    /**
     * Finds the first run of free sectors long enough to hold a payload, extending
     * past the end of the file if the interior is too fragmented.
     *
     * <p>First-fit rather than best-fit: runs here are one to eight sectors and
     * churn constantly as a player edits, so the bookkeeping a smarter policy needs
     * buys nothing measurable over scanning a bitset of a few hundred bits.
     */
    private int allocateSectors(int count) {
        int candidate = DATA_START_SECTOR;
        while (true) {
            int free = usedSectors.nextClearBit(candidate);
            int nextUsed = usedSectors.nextSetBit(free);
            if (nextUsed < 0 || nextUsed - free >= count) {
                usedSectors.set(free, free + count);
                return free;
            }
            candidate = nextUsed;
        }
    }

    private void releaseSectors(int offset, int length) {
        if (length <= 0 || offset < DATA_START_SECTOR) {
            return;
        }
        usedSectors.clear(offset, offset + sectorsFor(length));
    }

    private static int sectorsFor(int byteLength) {
        return (byteLength + SECTOR_BYTES - 1) / SECTOR_BYTES;
    }

    // ===============================================================
    // Channel I/O
    // ===============================================================

    private void writeFully(ByteBuffer buffer, long position) throws IOException {
        long at = position;
        while (buffer.hasRemaining()) {
            int written = channel.write(buffer, at);
            if (written <= 0) {
                throw new IOException(
                        "Write to " + path + " at " + at + " made no progress");
            }
            at += written;
        }
    }

    private void readFully(ByteBuffer buffer, long position, String what) throws IOException {
        long at = position;
        while (buffer.hasRemaining()) {
            int read = channel.read(buffer, at);
            if (read < 0) {
                throw new IOException(
                        path + " ends before its " + what
                        + " is complete; the file is truncated");
            }
            at += read;
        }
    }

    // ===============================================================
    // Lifecycle
    // ===============================================================

    /** @return the region coordinate this file holds. */
    RegionPos pos() {
        return pos;
    }

    @Override
    public synchronized void close() throws IOException {
        channel.force(true);
        channel.close();
    }

    @Override
    public String toString() {
        return "RegionFile[" + path.getFileName() + "]";
    }
}
