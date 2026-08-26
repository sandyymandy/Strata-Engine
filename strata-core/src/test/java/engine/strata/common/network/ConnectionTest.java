package engine.strata.common.network;

import engine.strata.common.network.packet.Packet;
import engine.strata.common.network.packet.PacketCodec;
import engine.strata.common.network.packet.PacketFormatException;
import engine.strata.common.network.packet.Packets;
import engine.strata.common.network.packet.clientbound.AddPlayerCBPacket;
import engine.strata.common.network.packet.clientbound.PlayerPositionCBPacket;
import engine.strata.common.network.packet.serverbound.LodRequestSBPacket;
import engine.strata.common.network.packet.serverbound.PlayerInputSBPacket;
import engine.strata.common.network.transport.Transport;
import engine.strata.common.testsupport.RecordingClientContext;
import engine.strata.common.testsupport.RecordingServerContext;
import engine.strata.common.testsupport.TestRegistries;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// ConnectionTest
// ===============================================================

/**
 * Covers the rule that a loopback transport will be able to break silently: packets
 * arrive on whatever thread the transport uses, and reach the game only when the tick
 * asks for them.
 *
 * <p>Over a socket this is enforced by physics. Over the in-process transport that
 * comes next it is enforced by nothing but this, and getting it wrong would leave
 * singleplayer working perfectly until the day a real socket appeared.
 */
final class ConnectionTest {

    /** Packets are registry content, so the backing store has to exist first. */
    @BeforeAll
    static void installRegistries() {
        TestRegistries.install();
    }


    // ===============================================================
    // Delivery happens on the tick, and only on the tick
    // ===============================================================

    @Test
    void arrivingPacketsWaitForTheTick() {
        FakeTransport transport = new FakeTransport();
        Connection<RecordingClientContext> connection =
                new Connection<>(transport, PacketFlow.CLIENT_BOUND);
        connection.setState(ConnectionState.PLAY);
        RecordingClientContext listener = new RecordingClientContext();

        transport.deliver(new AddPlayerCBPacket(1, 1, 2, 3, 0f, 0f));
        transport.deliver(new PlayerPositionCBPacket(0, 64, 0, 0, 0, 0, 0, 0, true, 1, 0L));

        assertEquals(2, connection.pending());
        assertTrue(listener.arrivals.isEmpty(),
                "nothing may reach the game between ticks");

        assertEquals(2, connection.tick(listener));
        assertEquals(2, listener.arrivals.size());
        assertEquals(0, connection.pending());
    }

    @Test
    void packetsAreDeliveredInTheOrderTheyArrived() {
        FakeTransport transport = new FakeTransport();
        Connection<RecordingClientContext> connection =
                new Connection<>(transport, PacketFlow.CLIENT_BOUND);
        connection.setState(ConnectionState.PLAY);
        RecordingClientContext listener = new RecordingClientContext();

        for (int i = 0; i < 5; i++) {
            transport.deliver(new AddPlayerCBPacket(i, i, 0, 0, 0f, 0f));
        }
        connection.tick(listener);

        for (int i = 0; i < 5; i++) {
            assertEquals(i, (int) listener.spawns.get(i)[1]);
        }
    }

    @Test
    void packetsArrivingOnAnotherThreadAreStillDeliveredOnTheTick() throws Exception {
        FakeTransport transport = new FakeTransport();
        Connection<RecordingClientContext> connection =
                new Connection<>(transport, PacketFlow.CLIENT_BOUND);
        connection.setState(ConnectionState.PLAY);
        RecordingClientContext listener = new RecordingClientContext();

        CountDownLatch sent = new CountDownLatch(1);
        Thread sender = new Thread(() -> {
            transport.deliver(new AddPlayerCBPacket(1, 0, 0, 0, 0f, 0f));
            sent.countDown();
        }, "test-transport");
        sender.start();
        assertTrue(sent.await(5, TimeUnit.SECONDS), "the sender thread should finish");

        assertTrue(listener.arrivals.isEmpty(),
                "the sending thread must not have reached the listener itself");

        connection.tick(listener);

        assertEquals(1, listener.arrivals.size());
        assertEquals(Thread.currentThread().getName(), listener.deliveredOn.get(0),
                "the packet arrived on the transport's thread and must be handled on "
                        + "the one that called tick");
    }

    // ===============================================================
    // What a connection refuses
    // ===============================================================

    @Test
    void sendingAPacketTheOtherSideWritesIsRefused() {
        FakeTransport transport = new FakeTransport();
        Connection<RecordingClientContext> client =
                new Connection<>(transport, PacketFlow.CLIENT_BOUND);
        client.setState(ConnectionState.PLAY);

        /* A client may send serverbound packets; this one is the server's to write. */
        assertThrows(PacketFormatException.class,
                () -> client.send(new AddPlayerCBPacket(1, 0, 0, 0, 0f, 0f)));
        assertTrue(transport.sent.isEmpty());
    }

    @Test
    void sendingAPacketForAnotherStateIsRefused() {
        FakeTransport transport = new FakeTransport();
        Connection<RecordingServerContext> server =
                new Connection<>(transport, PacketFlow.SERVER_BOUND);

        /* Still in HANDSHAKE: nothing that touches the world may travel yet. */
        assertThrows(PacketFormatException.class,
                () -> server.send(new PlayerPositionCBPacket(0, 0, 0, 0, 0, 0, 0, 0, false, 0, 0L)));
    }

    @Test
    void aFrameThatCannotBeTrustedClosesTheConnection() {
        FakeTransport transport = new FakeTransport();
        Connection<RecordingServerContext> server =
                new Connection<>(transport, PacketFlow.SERVER_BOUND);
        server.setState(ConnectionState.PLAY);
        RecordingServerContext listener = new RecordingServerContext();

        /* A client sending a packet only a server may write. */
        transport.deliverFrame(PacketCodec.encode(
                new PlayerPositionCBPacket(0, 0, 0, 0, 0, 0, 0, 0, false, 0, 0L)));

        assertFalse(transport.isOpen(),
                "a stream that produced one untrustworthy frame is not one to keep reading");
        assertEquals(0, server.tick(listener));
    }

    @Test
    void aWellFormedPacketStillReachesItsListener() {
        FakeTransport transport = new FakeTransport();
        Connection<RecordingServerContext> server =
                new Connection<>(transport, PacketFlow.SERVER_BOUND);
        server.setState(ConnectionState.PLAY);
        RecordingServerContext listener = new RecordingServerContext();

        transport.deliver(new PlayerInputSBPacket(1, 0, 0,
                PlayerInputSBPacket.FLAG_JUMP, 90f, 0f, 0, 12));
        transport.deliver(new LodRequestSBPacket(1, 5, 6, 7));
        server.tick(listener);

        assertEquals(1, listener.inputs.size());
        assertEquals(12, listener.inputs.get(0).sequence());
        assertEquals(1, listener.lodRequests.size());
        assertArrayEquals(new int[] {1, 5, 6, 7}, listener.lodRequests.get(0));
    }

    @Test
    void closingDropsWhatWasQueued() {
        FakeTransport transport = new FakeTransport();
        Connection<RecordingClientContext> connection =
                new Connection<>(transport, PacketFlow.CLIENT_BOUND);
        connection.setState(ConnectionState.PLAY);

        transport.deliver(new AddPlayerCBPacket(1, 0, 0, 0, 0f, 0f));
        connection.close();

        assertEquals(0, connection.pending());
        assertFalse(connection.isOpen());
    }

    // ===============================================================
    // Fixtures
    // ===============================================================

    /** A transport that hands frames straight over, so a test can play the peer. */
    private static final class FakeTransport implements Transport {

        private final List<byte[]> sent = new ArrayList<>();
        private FrameHandler handler;
        private boolean open = true;

        @Override
        public void onFrame(FrameHandler handler) {
            this.handler = handler;
        }

        @Override
        public void send(byte[] frame) {
            sent.add(frame);
        }

        /** Nothing is ever waiting: this hands frames straight over. */
        @Override
        public int outboundDepth() {
            return 0;
        }

        @Override
        public boolean isOpen() {
            return open;
        }

        @Override
        public void close() {
            open = false;
        }

        @Override
        public String peerName() {
            return "test-peer";
        }

        /** Encodes a packet as the peer would and pushes it in. */
        void deliver(Packet<?> packet) {
            deliverFrame(PacketCodec.encode(packet));
        }

        void deliverFrame(byte[] frame) {
            handler.onFrame(frame);
        }
    }

}
