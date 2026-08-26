package engine.strata.common.network.transport;

import engine.strata.api.data.VarInts;
import engine.strata.common.network.Connection;
import engine.strata.common.network.ConnectionState;
import engine.strata.common.network.PacketFlow;
import engine.strata.common.network.packet.PacketCodec;
import engine.strata.common.network.packet.Packets;
import engine.strata.common.network.packet.serverbound.PlayerInputSBPacket;
import engine.strata.common.network.transport.SocketListener;
import engine.strata.common.network.transport.SocketTransport;
import engine.strata.common.network.transport.Transport;
import engine.strata.common.testsupport.RecordingClientContext;
import engine.strata.common.testsupport.RecordingServerContext;
import engine.strata.common.testsupport.TestRegistries;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.DataOutputStream;
import java.io.IOException;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// SocketTransportTest
// ===============================================================

/**
 * Covers the socket, over real sockets on the loopback address.
 *
 * <p>The first half deliberately repeats what {@link MemoryTransportTest} asserts,
 * because the claim being tested is that the two are interchangeable. A test that
 * exercised the socket differently would be testing a different transport, which is the
 * one thing the interface says must not be possible to tell.
 *
 * <p>The second half is what only a stream needs: a read is not a frame, and a length
 * from a peer is not a promise.
 */
final class SocketTransportTest {

    /** Packets are registry content, so the backing store has to exist first. */
    @BeforeAll
    static void installRegistries() {
        TestRegistries.install();
    }


    private final List<AutoCloseable> open = new ArrayList<>();

    @AfterEach
    void closeEverything() {
        for (AutoCloseable closeable : open) {
            try {
                closeable.close();
            } catch (Exception ignored) {
                /* A test that failed may leave these in any state. */
            }
        }
    }

    // ===============================================================
    // The same things the loopback promises
    // ===============================================================

    @Test
    void whatOneSideSendsTheOtherReceives() throws Exception {
        Pair pair = connectedPair();
        List<byte[]> atServer = frames();
        pair.server.onFrame(atServer::add);
        pair.client.onFrame(frame -> { });

        pair.client.send(new byte[] {1, 2, 3});

        awaitCount(atServer, 1);
        assertArrayEquals(new byte[] {1, 2, 3}, atServer.get(0));
    }

    @Test
    void framesArriveInTheOrderTheyWereSent() throws Exception {
        Pair pair = connectedPair();
        List<byte[]> atServer = frames();
        pair.server.onFrame(atServer::add);
        pair.client.onFrame(frame -> { });

        for (int i = 1; i <= 50; i++) {
            pair.client.send(new byte[] {(byte) i});
        }

        awaitCount(atServer, 50);
        for (int i = 1; i <= 50; i++) {
            assertEquals((byte) i, atServer.get(i - 1)[0],
                    "arriving in order is what everything above a transport assumes");
        }
    }

    @Test
    void aFrameIsNotDeliveredOnTheSendersThread() throws Exception {
        Pair pair = connectedPair();
        List<String> deliveredOn = new CopyOnWriteArrayList<>();
        pair.server.onFrame(frame -> deliveredOn.add(Thread.currentThread().getName()));
        pair.client.onFrame(frame -> { });

        pair.client.send(new byte[] {1});

        awaitCount(deliveredOn, 1);
        assertNotEquals(Thread.currentThread().getName(), deliveredOn.get(0),
                "decoding is the receiver's cost, on a thread the receiver owns");
    }

    @Test
    void bothDirectionsCarry() throws Exception {
        Pair pair = connectedPair();
        List<byte[]> atServer = frames();
        List<byte[]> atClient = frames();
        pair.server.onFrame(atServer::add);
        pair.client.onFrame(atClient::add);

        pair.client.send(new byte[] {1});
        pair.server.send(new byte[] {2});

        awaitCount(atServer, 1);
        awaitCount(atClient, 1);
        assertEquals(1, atServer.get(0)[0]);
        assertEquals(2, atClient.get(0)[0]);
    }

    @Test
    void closingOneEndIsSeenByTheOther() throws Exception {
        Pair pair = connectedPair();
        pair.server.onFrame(frame -> { });
        pair.client.onFrame(frame -> { });

        pair.client.close();

        assertFalse(pair.client.isOpen());
        awaitClosed(pair.server);
    }

    @Test
    void sendingAfterCloseIsDroppedRatherThanThrown() throws Exception {
        Pair pair = connectedPair();
        pair.server.onFrame(frame -> { });
        pair.client.onFrame(frame -> { });
        pair.client.close();

        pair.client.send(new byte[] {1});

        assertFalse(pair.client.isOpen());
    }

    @Test
    void anEmptyFrameIsRefused() throws Exception {
        Pair pair = connectedPair();
        pair.client.onFrame(frame -> { });

        assertThrows(IllegalArgumentException.class, () -> pair.client.send(new byte[0]));
    }

    @Test
    void aPeerNameIsNotAnAddress() throws Exception {
        Pair pair = connectedPair();

        assertFalse(pair.client.peerName().contains("127.0.0.1"),
                "an interface that could report an address would eventually be asked "
                        + "to, and a host's address that reaches a log line has left "
                        + "the host");
        assertFalse(pair.client.peerName().contains(String.valueOf(pair.port)));
    }

    // ===============================================================
    // The whole stack over it
    // ===============================================================

    @Test
    void aPacketCrossesARealSocketAndArrivesOnTheTick() throws Exception {
        Pair pair = connectedPair();
        Connection<RecordingServerContext> server =
                new Connection<>(pair.server, PacketFlow.SERVER_BOUND);
        Connection<RecordingClientContext> client =
                new Connection<>(pair.client, PacketFlow.CLIENT_BOUND);
        server.setState(ConnectionState.PLAY);
        client.setState(ConnectionState.PLAY);
        RecordingServerContext listener = new RecordingServerContext();

        client.send(new PlayerInputSBPacket(
                1f, 0f, 0f, PlayerInputSBPacket.FLAG_SPRINT, 45f, 0f, 0, 7));

        awaitCount(listener.inputs, 1, () -> server.tick(listener));
        assertEquals(7, listener.inputs.get(0).sequence());
        assertTrue(listener.inputs.get(0).has(PlayerInputSBPacket.FLAG_SPRINT));
        assertEquals(Thread.currentThread().getName(), listener.handledOn.get(0),
                "only the tick may reach a listener, over a socket as over a loopback");
    }

    @Test
    void aLargePayloadSurvivesBeingSplitAcrossReads() throws Exception {
        Pair pair = connectedPair();
        List<byte[]> atServer = frames();
        pair.server.onFrame(atServer::add);
        pair.client.onFrame(frame -> { });

        byte[] big = new byte[256 * 1024];
        for (int i = 0; i < big.length; i++) {
            big[i] = (byte) i;
        }
        pair.client.send(big);

        awaitCount(atServer, 1);
        assertArrayEquals(big, atServer.get(0),
                "a quarter megabyte does not arrive in one read, and reassembling it is "
                        + "the whole of what framing is for");
    }

    // ===============================================================
    // What only a stream needs
    // ===============================================================

    @Test
    void aFrameArrivingOneByteAtATimeIsStillOneFrame() throws Exception {
        Raw raw = rawClient();
        List<byte[]> atServer = frames();
        raw.server.onFrame(atServer::add);

        byte[] frame = {9, 8, 7, 6, 5};
        raw.out.write(varint(frame.length));
        raw.out.flush();
        for (byte b : frame) {
            raw.out.write(new byte[] {b});
            raw.out.flush();
        }

        awaitCount(atServer, 1);
        assertArrayEquals(frame, atServer.get(0));
    }

    @Test
    void twoFramesInOneWriteAreTwoFrames() throws Exception {
        Raw raw = rawClient();
        List<byte[]> atServer = frames();
        raw.server.onFrame(atServer::add);

        java.io.ByteArrayOutputStream both = new java.io.ByteArrayOutputStream();
        both.write(varint(1));
        both.write(new byte[] {42});
        both.write(varint(2));
        both.write(new byte[] {43, 44});
        raw.out.write(both.toByteArray());
        raw.out.flush();

        awaitCount(atServer, 2);
        assertArrayEquals(new byte[] {42}, atServer.get(0));
        assertArrayEquals(new byte[] {43, 44}, atServer.get(1));
    }

    @Test
    void aDeclaredLengthOverTheCapClosesTheLink() throws Exception {
        Raw raw = rawClient();
        raw.server.onFrame(frame -> { });

        raw.out.write(varint(PacketCodec.MAX_FRAME_BYTES + 1));
        raw.out.flush();

        awaitClosed(raw.server);
    }

    @Test
    void aFrameTruncatedMidPayloadClosesTheLink() throws Exception {
        Raw raw = rawClient();
        List<byte[]> atServer = frames();
        raw.server.onFrame(atServer::add);

        raw.out.write(varint(64));
        raw.out.write(new byte[] {1, 2, 3});
        raw.out.flush();
        raw.socket.close();

        awaitClosed(raw.server);
        assertTrue(atServer.isEmpty(), "half a frame is not a frame");
    }

    @Test
    void aCleanDisconnectAtAFrameBoundaryClosesTheLink() throws Exception {
        Raw raw = rawClient();
        List<byte[]> atServer = frames();
        raw.server.onFrame(atServer::add);

        raw.out.write(varint(1));
        raw.out.write(new byte[] {5});
        raw.out.flush();
        awaitCount(atServer, 1);

        raw.socket.close();

        awaitClosed(raw.server);
    }

    // ===============================================================
    // Fixtures
    // ===============================================================

    private static final long TIMEOUT_MS = 5_000;

    /** A connected client and server transport, and the port they met on. */
    private static final class Pair {
        private SocketTransport client;
        private SocketTransport server;
        private int port;
    }

    /** A server transport, and a plain socket to feed it bytes by hand. */
    private static final class Raw {
        private SocketTransport server;
        private Socket socket;
        private DataOutputStream out;
    }

    private Pair connectedPair() throws Exception {
        SocketListener listener = SocketListener.bind(0);
        open.add(listener);

        Pair pair = new Pair();
        pair.port = listener.port();
        Thread accepting = new Thread(() -> {
            try {
                pair.server = listener.accept();
            } catch (IOException failed) {
                throw new IllegalStateException(failed);
            }
        }, "test-accept");
        accepting.start();

        pair.client = SocketTransport.connect("127.0.0.1", pair.port, (int) TIMEOUT_MS);
        accepting.join(TIMEOUT_MS);

        open.add(pair.client::close);
        open.add(() -> pair.server.close());
        listener.close();
        return pair;
    }

    private Raw rawClient() throws Exception {
        SocketListener listener = SocketListener.bind(0);
        open.add(listener);

        Raw raw = new Raw();
        Thread accepting = new Thread(() -> {
            try {
                raw.server = listener.accept();
            } catch (IOException failed) {
                throw new IllegalStateException(failed);
            }
        }, "test-accept");
        accepting.start();

        raw.socket = new Socket("127.0.0.1", listener.port());
        raw.socket.setTcpNoDelay(true);
        raw.out = new DataOutputStream(raw.socket.getOutputStream());
        accepting.join(TIMEOUT_MS);

        open.add(raw.socket::close);
        open.add(() -> raw.server.close());
        listener.close();
        return raw;
    }

    /** The length prefix the transport writes, produced independently of it. */
    private static byte[] varint(int value) throws IOException {
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        VarInts.write(new DataOutputStream(bytes), value);
        return bytes.toByteArray();
    }

    private static List<byte[]> frames() {
        return new CopyOnWriteArrayList<>();
    }

    private static void awaitCount(List<?> list, int expected) {
        awaitCount(list, expected, () -> { });
    }

    /** Waits for a list to fill, running {@code pump} each time round. */
    private static void awaitCount(List<?> list, int expected, Runnable pump) {
        long deadline = System.nanoTime() + TIMEOUT_MS * 1_000_000L;
        while (list.size() < expected && System.nanoTime() < deadline) {
            pump.run();
            Thread.onSpinWait();
        }
        assertEquals(expected, list.size(), "the far end never delivered them all");
    }

    private static void awaitClosed(Transport transport) {
        long deadline = System.nanoTime() + TIMEOUT_MS * 1_000_000L;
        while (transport.isOpen() && System.nanoTime() < deadline) {
            Thread.onSpinWait();
        }
        assertFalse(transport.isOpen(), "the link never noticed it was over");
    }

}
