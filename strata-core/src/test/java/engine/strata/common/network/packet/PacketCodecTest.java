package engine.strata.common.network.packet;

import engine.strata.api.data.DataContainer;
import engine.strata.api.data.VarInts;
import engine.strata.api.registry.Identifier;
import engine.strata.common.network.ConnectionState;
import engine.strata.common.network.PacketFlow;
import engine.strata.common.network.packet.Packet;
import engine.strata.common.network.packet.PacketCodec;
import engine.strata.common.network.packet.PacketFormatException;
import engine.strata.common.network.packet.PacketRegistry;
import engine.strata.common.network.packet.PacketSpec;
import engine.strata.common.network.packet.Packets;
import engine.strata.common.network.packet.clientbound.BlockUpdateCBPacket;
import engine.strata.common.network.packet.clientbound.ChunkDataCBPacket;
import engine.strata.common.network.packet.clientbound.EmptyChunksCBPacket;
import engine.strata.common.network.packet.clientbound.EmptyLodSectionCBPacket;
import engine.strata.common.network.packet.clientbound.LodSectionCBPacket;
import engine.strata.common.network.packet.clientbound.PlayerPositionCBPacket;
import engine.strata.common.network.packet.serverbound.BlockActionSBPacket;
import engine.strata.common.network.packet.serverbound.LodRequestSBPacket;
import engine.strata.common.network.packet.serverbound.PlayerInputSBPacket;
import engine.strata.common.registries.Registries;
import engine.strata.common.testsupport.TestRegistries;
import engine.strata.common.world.chunk.SectionPos;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// PacketCodecTest
// ===============================================================

/**
 * Covers the wire format before there is a wire.
 *
 * <p>Two things are being pinned down. Every packet must survive the round trip
 * unchanged, because a field that decodes to something else is a desync that looks
 * like a gameplay bug. And a frame that cannot be trusted must be refused rather than
 * interpreted &mdash; an id this build does not have, a packet travelling the wrong
 * way, or one arriving before the connection is in a state where it means anything.
 */
final class PacketCodecTest {

    /** Packets are registry content, so the backing store has to exist first. */
    @BeforeAll
    static void installRegistries() {
        TestRegistries.install();
    }


    // ===============================================================
    // Round trips
    // ===============================================================

    @Test
    void playerInputSurvivesTheRoundTrip() {
        PlayerInputSBPacket sent = new PlayerInputSBPacket(
                -1.0f, 0.5f, 1.0f,
                PlayerInputSBPacket.FLAG_JUMP | PlayerInputSBPacket.FLAG_SPRINT,
                87.5f, -12.25f, 3, 4211);

        PlayerInputSBPacket received = (PlayerInputSBPacket) roundTrip(
                sent, ConnectionState.PLAY, PacketFlow.SERVER_BOUND);

        assertEquals(sent, received);
        assertTrue(received.has(PlayerInputSBPacket.FLAG_SPRINT));
        assertFalse(received.has(PlayerInputSBPacket.FLAG_CROUCH));
    }

    @Test
    void playerPositionSurvivesTheRoundTrip() {
        PlayerPositionCBPacket sent = new PlayerPositionCBPacket(
                -1024.5, 91.125, 77.0, 180.0f, -45.5f,
                -3.25, 12.5, 0.75, false, 4211, 918_273L);

        assertEquals(sent, roundTrip(sent, ConnectionState.PLAY, PacketFlow.CLIENT_BOUND));
    }

    @Test
    void playerPositionCarriesTheStateAReplayNeeds() {
        PlayerPositionCBPacket sent = new PlayerPositionCBPacket(
                0, 64, 0, 0f, 0f, 1.5, -9.75, -0.5, true, 12, 5L);

        PlayerPositionCBPacket received = (PlayerPositionCBPacket) roundTrip(
                sent, ConnectionState.PLAY, PacketFlow.CLIENT_BOUND);

        assertEquals(1.5, received.velX(),
                "a correction that restored position but not momentum re-diverges "
                        + "on the very next tick instead of converging");
        assertEquals(-9.75, received.velY());
        assertEquals(-0.5, received.velZ());
        assertTrue(received.onGround());
    }

    @Test
    void blockActionSurvivesTheRoundTrip() {
        BlockActionSBPacket sent = new BlockActionSBPacket(
                BlockActionSBPacket.Action.PLACE, -30, 64, 8, 17);

        BlockActionSBPacket received = (BlockActionSBPacket) roundTrip(
                sent, ConnectionState.PLAY, PacketFlow.SERVER_BOUND);

        assertEquals(sent, received);
        assertEquals(-30, received.pos().getX());
    }

    @Test
    void blockUpdateSurvivesTheRoundTrip() {
        BlockUpdateCBPacket sent = new BlockUpdateCBPacket(1, -2, 3, 512);

        assertEquals(sent, roundTrip(sent, ConnectionState.PLAY, PacketFlow.CLIENT_BOUND));
    }

    @Test
    void chunkPayloadArrivesByteForByte() {
        byte[] payload = new byte[4096];
        for (int i = 0; i < payload.length; i++) {
            payload[i] = (byte) (i * 31);
        }
        ChunkDataCBPacket sent = new ChunkDataCBPacket(-4, 0, 9, payload);

        ChunkDataCBPacket received = (ChunkDataCBPacket) roundTrip(
                sent, ConnectionState.PLAY, PacketFlow.CLIENT_BOUND);

        assertEquals(sent.pos(), received.pos());
        assertArrayEquals(payload, received.payload(),
                "the chunk payload is the save format; a byte lost here is a corrupted chunk");
    }

    @Test
    void anEmptyChunkBatchSurvivesTheRoundTrip() {
        EmptyChunksCBPacket sent = new EmptyChunksCBPacket(java.util.List.of(
                engine.strata.common.world.chunk.ChunkPos.pack(-3, 12, 400),
                engine.strata.common.world.chunk.ChunkPos.pack(0, 0, 0),
                engine.strata.common.world.chunk.ChunkPos.pack(511, -7, -511)));

        EmptyChunksCBPacket received = (EmptyChunksCBPacket) roundTrip(
                sent, ConnectionState.PLAY, PacketFlow.CLIENT_BOUND);

        assertEquals(sent, received,
                "every position in the batch is a hole the client would otherwise wait on");
    }

    @Test
    void aLodRequestSurvivesTheRoundTrip() {
        LodRequestSBPacket sent = new LodRequestSBPacket(3, -12, 4, 900);

        LodRequestSBPacket received = (LodRequestSBPacket) roundTrip(
                sent, ConnectionState.PLAY, PacketFlow.SERVER_BOUND);

        assertEquals(sent, received);
        assertEquals(3, received.pos().level());
    }

    @Test
    void aCoarseSectionArrivesVoxelForVoxel() {
        short[] voxels = terrainLikeSection();
        LodSectionCBPacket sent = new LodSectionCBPacket(2, 7, -1, 3, voxels);

        LodSectionCBPacket received = (LodSectionCBPacket) roundTrip(
                sent, ConnectionState.PLAY, PacketFlow.CLIENT_BOUND);

        assertEquals(sent.pos(), received.pos());
        assertArrayEquals(voxels, received.voxels(),
                "a run-length layout that loses a voxel is terrain that draws wrong");
    }

    @Test
    void aCoarseSectionOfOneBlockCostsAlmostNothing() {
        short[] voxels = new short[LodSectionCBPacket.VOXEL_COUNT];
        Arrays.fill(voxels, (short) 3);

        byte[] frame = PacketCodec.encode(new LodSectionCBPacket(1, 0, 0, 0, voxels));

        /*
         * The reason the payload is run-length encoded at all: a uniform section is
         * one run, and a client filling its rings asks for thousands of sections that
         * are exactly that. Raw it would be 64 KiB apiece.
         */
        assertTrue(frame.length < 128,
                "a section of one repeated id encoded to " + frame.length + " bytes");
    }

    @Test
    void anEmptyCoarseSectionSurvivesTheRoundTrip() {
        EmptyLodSectionCBPacket sent = new EmptyLodSectionCBPacket(4, 2, -8, 0);

        EmptyLodSectionCBPacket received = (EmptyLodSectionCBPacket) roundTrip(
                sent, ConnectionState.PLAY, PacketFlow.CLIENT_BOUND);

        assertEquals(sent, received);
        assertEquals(4, received.pos().level(),
                "a section that resolved to air is an answer, and has to arrive as one");
    }

    @Test
    void aLevelNoCoarseSectionHasIsRefused() {
        /*
         * Level 0 is a chunk, and chunks travel as chunks. Serving one here would mean
         * two paths delivering the same volume at the same detail.
         */
        assertThrows(IllegalArgumentException.class,
                () -> new LodRequestSBPacket(0, 0, 0, 0));
        assertThrows(IllegalArgumentException.class,
                () -> new LodRequestSBPacket(SectionPos.MAX_LEVEL + 1, 0, 0, 0));
    }

    @Test
    void aCoarseSectionPayloadThatOverrunsItsGridIsRefused() {
        /*
         * The run lengths come from the far end, so a payload claiming more voxels
         * than a section holds must be refused rather than sized from.
         */
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(body)) {
            VarInts.write(out, LodSectionCBPacket.VOXEL_COUNT + 1);
            out.writeShort(1);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        DataContainer fields = DataContainer.create()
                .putInt("l", 1).putInt("x", 0).putInt("y", 0).putInt("z", 0)
                .putBytes("v", body.toByteArray());
        byte[] frame = frame(LodSectionCBPacket.SPEC.wireId(), fields);

        assertThrows(PacketFormatException.class,
                () -> PacketCodec.decode(frame, ConnectionState.PLAY, PacketFlow.CLIENT_BOUND));
    }

    @Test
    void anUnknownBlockActionCodeIsRefused() {
        DataContainer fields = DataContainer.create()
                .putInt("a", 99).putInt("x", 0).putInt("y", 0).putInt("z", 0).putInt("s", 0);
        byte[] frame = frame(BlockActionSBPacket.SPEC.wireId(), fields);

        assertThrows(PacketFormatException.class,
                () -> PacketCodec.decode(frame, ConnectionState.PLAY, PacketFlow.SERVER_BOUND));
    }

    // ===============================================================
    // Frames that must be refused
    // ===============================================================

    @Test
    void anIdThisBuildDoesNotHaveIsRefused() {
        byte[] frame = frame(PacketRegistry.count() + 50, DataContainer.create());

        PacketFormatException failure = assertThrows(PacketFormatException.class,
                () -> PacketCodec.decode(frame, ConnectionState.PLAY, PacketFlow.SERVER_BOUND));
        assertTrue(failure.getMessage().contains("Unknown packet id"), failure.getMessage());
    }

    @Test
    void aPacketTravellingTheWrongWayIsRefused() {
        byte[] frame = PacketCodec.encode(
                new BlockUpdateCBPacket(0, 0, 0, 1));

        /* A client sending the server a packet only the server may write. */
        PacketFormatException failure = assertThrows(PacketFormatException.class,
                () -> PacketCodec.decode(frame, ConnectionState.PLAY, PacketFlow.SERVER_BOUND));
        assertTrue(failure.getMessage().contains("cannot be received"), failure.getMessage());
    }

    @Test
    void aPlayPacketArrivingBeforePlayIsRefused() {
        byte[] frame = PacketCodec.encode(
                new PlayerInputSBPacket(0, 0, 0, 0, 0, 0, 0, 1));

        PacketFormatException failure = assertThrows(PacketFormatException.class,
                () -> PacketCodec.decode(frame, ConnectionState.LOGIN, PacketFlow.SERVER_BOUND));
        assertTrue(failure.getMessage().contains("belongs to state"), failure.getMessage());
    }

    @Test
    void anEmptyFrameIsRefused() {
        assertThrows(PacketFormatException.class,
                () -> PacketCodec.decode(new byte[0], ConnectionState.PLAY, PacketFlow.SERVER_BOUND));
    }

    @Test
    void aTruncatedPayloadIsRefused() {
        byte[] whole = PacketCodec.encode(
                new PlayerInputSBPacket(1, 0, 0, 0, 0, 0, 0, 7));
        byte[] cut = Arrays.copyOf(whole, whole.length / 2);

        assertThrows(PacketFormatException.class,
                () -> PacketCodec.decode(cut, ConnectionState.PLAY, PacketFlow.SERVER_BOUND));
    }

    // ===============================================================
    // The registry itself
    // ===============================================================

    @Test
    void idsAreSortedIdentifierOrder() {
        /*
         * Sorted rather than declaration order, so an id depends on which packets exist
         * and not on where their lines sit. That is the property a plugin needs: two
         * machines load plugins in dependency-graph order and nothing promises the orders
         * match, while both can sort the same set the same way.
         */
        List<Identifier> expected = List.of(
                Identifier.ofEngine("add_player"),
                Identifier.ofEngine("block_action"),
                Identifier.ofEngine("block_update"),
                Identifier.ofEngine("chat"),
                Identifier.ofEngine("chat_message"),
                Identifier.ofEngine("chunk_data"),
                Identifier.ofEngine("disconnect"),
                Identifier.ofEngine("empty_chunks"),
                Identifier.ofEngine("empty_lod_section"),
                Identifier.ofEngine("hello"),
                Identifier.ofEngine("lod_request"),
                Identifier.ofEngine("lod_section"),
                Identifier.ofEngine("login_success"),
                Identifier.ofEngine("player_input"),
                Identifier.ofEngine("player_moved"),
                Identifier.ofEngine("player_position"),
                Identifier.ofEngine("remove_player"),
                Identifier.ofEngine("system_message"));

        assertEquals(expected.size(), PacketRegistry.count());
        for (int wireId = 0; wireId < expected.size(); wireId++) {
            PacketSpec<?, ?> type = Registries.PACKET.get(expected.get(wireId));
            assertNotNull(type, expected.get(wireId) + " is not registered");
            assertEquals(wireId, type.wireId(),
                    expected.get(wireId) + " should hold the id its sort position gives it");
        }
    }

    @Test
    void theFingerprintCoversTheWholeTableAndIsStable() {
        assertEquals(PacketRegistry.fingerprint(), PacketRegistry.fingerprint(),
                "a build's own table cannot fingerprint two ways");
        assertNotEquals(0L, PacketRegistry.fingerprint());
    }

    @Test
    void registeringTheSameIdentifierTwiceFails() {
        assertThrows(IllegalStateException.class, () ->
                PacketRegistry.register(PacketSpec
                        .serverbound(Identifier.ofEngine("player_input"), ConnectionState.PLAY,
                                PlayerInputSBPacket.CODEC)
                        .handler((packet, context) -> { })));
    }

    // ===============================================================
    // Helpers
    // ===============================================================

    private static Packet<?> roundTrip(Packet<?> packet, ConnectionState state, PacketFlow flow) {
        return PacketCodec.decode(PacketCodec.encode(packet), state, flow);
    }

    /**
     * A section shaped like real coarse terrain: solid below a height that varies with
     * position, air above it. Uniform sections would make the run-length layout look
     * better than it is, and random noise would make it look worse than it ever is.
     */
    private static short[] terrainLikeSection() {
        int size = SectionPos.SIZE;
        short[] voxels = new short[LodSectionCBPacket.VOXEL_COUNT];
        for (int y = 0; y < size; y++) {
            for (int z = 0; z < size; z++) {
                for (int x = 0; x < size; x++) {
                    int surface = 12 + ((x * 3 + z * 5) % 7);
                    if (y < surface) {
                        voxels[(y * size + z) * size + x] = (short) (y == surface - 1 ? 2 : 1);
                    }
                }
            }
        }
        return voxels;
    }

    /** Builds a frame by hand, for ids and payloads no encoder would produce. */
    private static byte[] frame(int id, DataContainer fields) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            VarInts.write(out, id);
            out.write(fields.encode());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return bytes.toByteArray();
    }
}
