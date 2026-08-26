package engine.strata.common.world.storage;

import engine.strata.api.data.DataContainer;
import engine.strata.api.data.VarInts;
import engine.strata.api.registry.RegistryRemap;
import engine.strata.common.world.chunk.Chunk;
import engine.strata.common.world.chunk.ChunkSnapshot;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;

// ===============================================================
// ChunkCodec
// ===============================================================

/**
 * Converts a {@link ChunkSnapshot} to and from the binary payload a region sector
 * holds.
 *
 * <p>The payload mirrors the in-memory representation almost exactly &mdash; a
 * palette of global state ids and the bit-packed indices over it &mdash; which is
 * the point of having palettised storage at all: the same structure serves memory,
 * disk and, later, the wire, so none of the three pays a translation cost. There is
 * no per-voxel encode loop; the packed longs are written straight through.
 *
 * <p>Counts and ids go out as varints because almost all of them are small. The
 * index array does not: it is dense binary that a varint scheme would only inflate,
 * and the compression pass afterwards handles it far better.
 *
 * <h2>What is not here yet</h2>
 *
 * <h2>Sections</h2>
 *
 * <p>The voxels are followed by a tail of numbered, length-prefixed sections. This
 * is how everything that is not a block reaches disk &mdash; addon data on the
 * chunk, per-block data channels, and later entities and biomes &mdash; without any
 * of them being wired into the payload's fixed layout.
 *
 * <p>The length prefix is what makes the tail extensible rather than merely
 * present. A reader skips a section it does not recognise instead of failing, so a
 * world written by a build with biomes still loads in one without them, minus what
 * it cannot interpret. Adding a section is therefore not a format change and needs
 * no version bump.
 *
 * <h2>Uniform chunks</h2>
 *
 * <p>A uniform chunk never reaches this codec. Its single state id lives in the
 * region header entry and it occupies no sector at all, which in an unbounded
 * vertical world &mdash; mostly air &mdash; is where the bulk of the saving comes
 * from.
 */
final class ChunkCodec {

    /**
     * Section ids.
     *
     * <p>Numeric and permanent. A retired section keeps its id rather than freeing
     * it for reuse, so an old world fails to interpret that section instead of
     * silently reading it as whatever claimed the id next.
     */
    private static final int SECTION_PERSISTENT_DATA = 1;
    private static final int SECTION_BLOCK_DATA = 2;

    /**
     * Reserved for entities. Not written yet: storing entities needs the lifecycle
     * around them &mdash; despawn on unload, respawn on load, physics body
     * registration &mdash; which is a change to the entity system rather than to
     * this format. The id is claimed so that work does not have to renumber anything.
     */
    private static final int SECTION_ENTITIES = 3;

    /** Guards against a corrupt count driving an unbounded read loop. */
    private static final int MAX_SECTIONS = 64;

    private ChunkCodec() {
    }

    // ===============================================================
    // Encoding
    // ===============================================================

    /**
     * Encodes a snapshot into its uncompressed payload.
     *
     * @param snapshot the captured chunk contents; must not be uniform.
     * @return the payload bytes.
     */
    static byte[] encode(ChunkSnapshot snapshot) {
        /*
         * A uniform chunk normally needs no payload at all — its state id lives in
         * the region header entry. It reaches this codec only when it carries
         * something else, such as addon data on an otherwise empty chunk, and then a
         * palette of one is the encoding: the index array is skipped entirely, so the
         * voxels still cost nothing and only the sections take space.
         */
        boolean uniform = snapshot.isUniform();
        int[] palette = uniform ? new int[]{snapshot.uniformStateId()} : snapshot.palette();
        long[] indices = uniform ? null : snapshot.indices();

        ByteArrayOutputStream bytes = new ByteArrayOutputStream(
                palette.length * 3 + (indices == null ? 0 : indices.length * Long.BYTES) + 16);

        try (DataOutputStream out = new DataOutputStream(bytes)) {
            VarInts.write(out, SaveVersion.CHUNK.current());

            VarInts.write(out, palette.length);
            for (int stateId : palette) {
                VarInts.write(out, stateId);
            }

            /*
             * One palette entry means every voxel resolves to it, so the indices carry
             * no information and are omitted rather than written as a block of zeroes.
             */
            if (palette.length > 1) {
                out.writeByte(snapshot.bitsPerEntry());
                VarInts.write(out, indices.length);
                for (long packed : indices) {
                    out.writeLong(packed);
                }
            }

            writeSections(out, snapshot);
        } catch (IOException e) {
            /* A ByteArrayOutputStream cannot fail; anything here is a genuine defect. */
            throw new UncheckedIOException(
                    "Encoding " + snapshot + " failed", e);
        }

        return bytes.toByteArray();
    }

    /**
     * Writes the section tail: a count, then each section's id, byte length and body.
     *
     * <p>Only sections with something in them are written. A chunk of plain terrain
     * &mdash; which is nearly every chunk &mdash; emits a single zero byte here.
     */
    private static void writeSections(DataOutputStream out, ChunkSnapshot snapshot)
            throws IOException {
        byte[] persistent = snapshot.persistentData() == null
                ? null : snapshot.persistentData().encode();
        byte[] blocks = snapshot.blockData() == null
                ? null : snapshot.blockData().encode();

        int count = (persistent == null ? 0 : 1) + (blocks == null ? 0 : 1);
        VarInts.write(out, count);

        if (persistent != null) {
            writeSection(out, SECTION_PERSISTENT_DATA, persistent);
        }
        if (blocks != null) {
            writeSection(out, SECTION_BLOCK_DATA, blocks);
        }
    }

    private static void writeSection(DataOutputStream out, int id, byte[] body) throws IOException {
        VarInts.write(out, id);
        VarInts.write(out, body.length);
        out.write(body);
    }

    // ===============================================================
    // Decoding
    // ===============================================================

    /**
     * Decodes a payload, translating every palette entry into the live id space.
     *
     * <p>The remap is applied here rather than after the fact because the palette is
     * the only place state ids appear: the packed indices address the palette, not
     * the id space, so translating a few palette entries remaps the whole chunk. A
     * 32768-voxel rewrite is never needed.
     *
     * @param chunkX  chunk X the payload belongs to.
     * @param payload the uncompressed payload bytes.
     * @param remap   translation from the save's id space into the live one.
     * @return the decoded and remapped snapshot.
     * @throws IllegalArgumentException if the payload is malformed, truncated, or
     *                                  internally inconsistent.
     */
    static ChunkSnapshot decode(int chunkX, int chunkY, int chunkZ,
                                byte[] payload, RegistryRemap remap) {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(payload))) {
            int version = VarInts.read(in);
            SaveVersion.CHUNK.require(version);

            int paletteCount = VarInts.read(in);
            if (paletteCount < 1 || paletteCount > Chunk.VOLUME) {
                throw new IllegalArgumentException(
                        "Chunk [" + chunkX + ", " + chunkY + ", " + chunkZ
                        + "] declares a palette of " + paletteCount + " states, outside the "
                        + "possible range of 1 to " + Chunk.VOLUME);
            }

            int[] palette = new int[paletteCount];
            for (int i = 0; i < paletteCount; i++) {
                palette[i] = remap.map(VarInts.read(in));
            }

            if (paletteCount == 1) {
                /* Uniform: no index array was written. See the encoder. */
                ChunkSnapshot uniform =
                        ChunkSnapshot.ofUniform(chunkX, chunkY, chunkZ, palette[0]);
                return readSections(in, chunkX, chunkY, chunkZ, uniform);
            }

            int bitsPerEntry = in.readByte() & 0xFF;
            int longCount = VarInts.read(in);
            int expectedLongs = packedLongsFor(bitsPerEntry);
            if (longCount != expectedLongs) {
                throw new IllegalArgumentException(
                        "Chunk [" + chunkX + ", " + chunkY + ", " + chunkZ
                        + "] declares " + longCount + " packed longs but " + bitsPerEntry
                        + "-bit indices over " + Chunk.VOLUME + " voxels need " + expectedLongs);
            }

            long[] indices = new long[longCount];
            for (int i = 0; i < longCount; i++) {
                indices[i] = in.readLong();
            }

            ChunkSnapshot snapshot =
                    ChunkSnapshot.ofPalette(chunkX, chunkY, chunkZ, palette, bitsPerEntry, indices);
            return readSections(in, chunkX, chunkY, chunkZ, snapshot);
        } catch (IOException e) {
            throw new IllegalArgumentException(
                    "Chunk [" + chunkX + ", " + chunkY + ", " + chunkZ
                    + "] payload is truncated", e);
        }
    }

    /**
     * Reads the section tail, attaching what this build understands and skipping
     * what it does not.
     *
     * <p>An unrecognised section is stepped over by its length rather than treated
     * as an error. That is the entire point of the length prefix: a world written by
     * a build with sections this one lacks still loads, minus what it cannot
     * interpret, and the data it could not read is simply not carried forward.
     */
    private static ChunkSnapshot readSections(DataInputStream in, int chunkX, int chunkY,
                                              int chunkZ, ChunkSnapshot snapshot)
            throws IOException {
        int sectionCount = VarInts.read(in);
        if (sectionCount > MAX_SECTIONS) {
            throw new IllegalArgumentException(
                    "Chunk [" + chunkX + ", " + chunkY + ", " + chunkZ
                    + "] declares " + sectionCount + " sections, past the limit of " + MAX_SECTIONS);
        }

        DataContainer persistentData = null;
        DataContainer blockData = null;

        for (int i = 0; i < sectionCount; i++) {
            int id = VarInts.read(in);
            int length = VarInts.read(in);

            byte[] body = new byte[length];
            in.readFully(body);

            /*
             * Wrapped, not parsed. Most chunks that carry data are only carrying it:
             * loaded, never inspected, and written back unchanged when they unload.
             * Deferring the parse means that whole path costs a byte copy instead of
             * a tree of containers and boxed values, and a chunk that is inspected
             * pays exactly what it would have anyway.
             */
            switch (id) {
                case SECTION_PERSISTENT_DATA -> persistentData = DataContainer.lazy(body);
                case SECTION_BLOCK_DATA -> blockData = DataContainer.lazy(body);
                default -> { /* Not ours; already stepped over by its length. */ }
            }
        }

        return snapshot.withDecodedExtras(persistentData, blockData);
    }

    /**
     * @param bitsPerEntry a packed index width.
     * @return how many longs a full chunk of indices occupies at that width.
     * @throws IllegalArgumentException if the width is not one the packing supports.
     */
    private static int packedLongsFor(int bitsPerEntry) {
        if (bitsPerEntry != 1 && bitsPerEntry != 2 && bitsPerEntry != 4
                && bitsPerEntry != 8 && bitsPerEntry != 16 && bitsPerEntry != 32) {
            throw new IllegalArgumentException(
                    bitsPerEntry + " bits per index is not a supported "
                    + "width; entries must be a power-of-two width so they divide a long evenly");
        }
        int entriesPerLong = Long.SIZE / bitsPerEntry;
        return (Chunk.VOLUME + entriesPerLong - 1) / entriesPerLong;
    }
}
