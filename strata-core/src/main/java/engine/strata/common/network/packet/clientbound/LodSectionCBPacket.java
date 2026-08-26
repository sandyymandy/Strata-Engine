package engine.strata.common.network.packet.clientbound;

import engine.strata.api.data.DataCodec;
import engine.strata.api.data.VarInts;
import engine.strata.api.registry.Identifier;
import engine.strata.common.network.ConnectionState;
import engine.strata.common.network.context.ClientContext;
import engine.strata.common.network.packet.Packet;
import engine.strata.common.network.packet.PacketSpec;
import engine.strata.common.world.chunk.SectionPos;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Arrays;

// ===============================================================
// LodSectionCBPacket
// ===============================================================

/**
 * A coarse section's voxels, in answer to a request for it.
 *
 * <p>What travels is the downsampled block ids and nothing else. The receiving side
 * turns them into geometry, which is where that work belongs: meshing needs the
 * material table and the greedy mesher, and both are the view's, so a server that
 * meshed would be a server that had to know how the world looks.
 *
 * <h2>The payload has its own layout</h2>
 *
 * <p>A section is {@link SectionPos#SIZE}³ voxels of {@code short}, which is 64 KiB
 * raw, and a full set of rings is thousands of sections. Written a field at a time
 * that would be an absurd way to say very little: coarse terrain is long runs of one
 * id, mostly stone and mostly air. So the voxels go into a single {@code bytes} field
 * run-length encoded &mdash; a varint run length and the id it repeats &mdash; which
 * is the same trade {@link ChunkDataCBPacket} makes by carrying the palettised save
 * format rather than a value per voxel.
 *
 * <p>{@code ChunkCodec} is deliberately not reused. It encodes a chunk snapshot, which
 * is a palette and packed indices over it, and a coarse section is a plain array that
 * never was a chunk and has no storage behind it to snapshot.
 *
 * @param level  the detail level, {@code 1..}{@link SectionPos#MAX_LEVEL}.
 * @param x      section X in that level's grid.
 * @param y      section Y in that level's grid.
 * @param z      section Z in that level's grid.
 * @param voxels the {@link SectionPos#SIZE}³ block ids, indexed
 *               {@code (y·SIZE + z)·SIZE + x}.
 */
public record LodSectionCBPacket(int level, int x, int y, int z, short[] voxels)
        implements Packet<ClientContext> {

    /** Voxels in one section, at any level. */
    public static final int VOXEL_COUNT = SectionPos.SIZE * SectionPos.SIZE * SectionPos.SIZE;

    /**
     * @throws IllegalArgumentException if the level is not one a coarse section can be
     *                                  sent for, or the voxels are not a whole section.
     *                                  A section that is entirely air is not sent as a
     *                                  grid of zeroes &mdash; it travels as
     *                                  {@link EmptyLodSectionCBPacket}, which is a
     *                                  result rather than an absence.
     */
    public LodSectionCBPacket {
        if (level < 1 || level > SectionPos.MAX_LEVEL) {
            throw new IllegalArgumentException(
                    "Coarse section level out of range [1, "
                            + SectionPos.MAX_LEVEL + "]: " + level);
        }
        if (voxels == null || voxels.length != VOXEL_COUNT) {
            throw new IllegalArgumentException(
                    "Section [" + level + ", " + x + ", " + y + ", " + z
                            + "] carries " + (voxels == null ? "no" : String.valueOf(voxels.length))
                            + " voxels, not " + VOXEL_COUNT);
        }
    }

    public static final DataCodec<LodSectionCBPacket> CODEC = DataCodec.of(
            (packet, target) -> target
                    .putInt("l", packet.level())
                    .putInt("x", packet.x())
                    .putInt("y", packet.y())
                    .putInt("z", packet.z())
                    .putBytes("v", encodeVoxels(packet.voxels())),
            source -> new LodSectionCBPacket(
                    source.getInt("l"),
                    source.getInt("x"), source.getInt("y"), source.getInt("z"),
                    decodeVoxels(source.getBytes("v"))));

    public static final PacketSpec<LodSectionCBPacket, ClientContext> SPEC = PacketSpec
            .clientbound(Identifier.ofEngine("lod_section"), ConnectionState.PLAY, CODEC)
            .handler((packet, context) -> context.lod().acceptSection(
                    packet.level(), packet.x(), packet.y(), packet.z(), packet.voxels()));

    @Override
    public PacketSpec<?, ?> spec() {
        return SPEC;
    }

    /** @return the section these voxels are for. */
    public SectionPos pos() {
        return new SectionPos(level, x, y, z);
    }

    // ===============================================================
    // Payload
    // ===============================================================

    /**
     * Run-length encodes the voxel grid.
     *
     * @param voxels a whole section's block ids.
     * @return the payload bytes.
     */
    private static byte[] encodeVoxels(short[] voxels) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(1024);
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            int at = 0;
            while (at < VOXEL_COUNT) {
                short value = voxels[at];
                int run = 1;
                while (at + run < VOXEL_COUNT && voxels[at + run] == value) {
                    run++;
                }
                VarInts.write(out, run);
                out.writeShort(value);
                at += run;
            }
        } catch (IOException e) {
            /* A ByteArrayOutputStream does not do I/O, so this cannot happen. */
            throw new UncheckedIOException(
                    "Encoding a coarse section failed", e);
        }
        return bytes.toByteArray();
    }

    /**
     * Reads a run-length encoded voxel grid.
     *
     * <p>Every failure mode is checked rather than trusted, because the run lengths
     * come from the far end: a run that overruns the grid, a grid that ends short, and
     * trailing bytes after a complete grid are each a malformed payload and are
     * refused. The decoder allocates a fixed {@link #VOXEL_COUNT} array up front and
     * never sizes anything from what it has read.
     *
     * @param payload the encoded voxels.
     * @return the decoded grid.
     * @throws IllegalArgumentException if the payload is not one whole section.
     */
    private static short[] decodeVoxels(byte[] payload) {
        if (payload == null || payload.length == 0) {
            throw new IllegalArgumentException(
                    "A coarse section arrived with no voxels");
        }

        short[] voxels = new short[VOXEL_COUNT];
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(payload))) {
            int at = 0;
            while (at < VOXEL_COUNT) {
                int run = VarInts.read(in);
                short value = in.readShort();
                if (run < 1 || run > VOXEL_COUNT - at) {
                    throw new IllegalArgumentException(
                            "Coarse section run of " + run
                                    + " does not fit the " + (VOXEL_COUNT - at)
                                    + " voxels left to fill");
                }
                Arrays.fill(voxels, at, at + run, value);
                at += run;
            }
            if (in.available() > 0) {
                throw new IllegalArgumentException(
                        "Coarse section has " + in.available()
                                + " bytes past the end of its voxels");
            }
        } catch (IOException e) {
            throw new IllegalArgumentException(
                    "Coarse section payload is truncated", e);
        }
        return voxels;
    }

    // ===============================================================
    // Value Semantics
    // ===============================================================

    /*
     * A record's generated equals compares the voxel array by identity, which would
     * make two decodings of one section unequal — a section that survived the round
     * trip perfectly would compare as a different one. The array is compared by
     * contents instead.
     */

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        return other instanceof LodSectionCBPacket section
                && level == section.level && x == section.x
                && y == section.y && z == section.z
                && Arrays.equals(voxels, section.voxels);
    }

    @Override
    public int hashCode() {
        return ((level * 31 + x) * 31 + y) * 31 + z;
    }

    @Override
    public String toString() {
        return "LodSectionCBPacket[L" + level + ", " + x + ", " + y + ", " + z + "]";
    }
}
