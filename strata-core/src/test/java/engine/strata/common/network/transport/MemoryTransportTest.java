package engine.strata.common.network.transport;

import engine.strata.common.network.Connection;
import engine.strata.common.network.ConnectionState;
import engine.strata.common.network.PacketFlow;
import engine.strata.common.network.packet.Packets;
import engine.strata.common.network.packet.clientbound.AddPlayerCBPacket;
import engine.strata.common.network.packet.clientbound.PlayerPositionCBPacket;
import engine.strata.common.network.packet.clientbound.RemovePlayerCBPacket;
import engine.strata.common.network.packet.serverbound.LodRequestSBPacket;
import engine.strata.common.network.packet.serverbound.PlayerInputSBPacket;
import engine.strata.common.network.transport.MemoryTransport;
import engine.strata.common.network.transport.NetworkLatency;
import engine.strata.common.testsupport.RecordingClientContext;
import engine.strata.common.testsupport.RecordingServerContext;
import engine.strata.common.testsupport.TestRegistries;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// MemoryTransportTest
// ===============================================================

/**
 * Covers the loopback link, and then the whole stack over it.
 *
 * <p>The end-to-end tests are the ones that matter: a packet leaving a client,
 * crossing the real codec, and arriving at a server listener on the server's tick is
 * the first evidence that the two sides are genuinely separate rather than merely
 * arranged to look that way.
 *
 * <p>Delivery is asynchronous, so these wait rather than assert immediately &mdash;
 * but they wait on a barrier through the receiving side's own thread
 * ({@link MemoryTransport.Pair#settle}), not on a sleep. Everything posted before the
 * barrier has run when it returns, which makes the ordering assertions below as exact
 * as they were when delivery happened on the caller's thread.
 */
final class MemoryTransportTest {

    /** Packets are registry content, so the backing store has to exist first. */
    @BeforeAll
    static void installRegistries() {
        TestRegistries.install();
    }


    // ===============================================================
    // The link itself
    // ===============================================================

    @Test
    void whatOneSideSendsTheOtherReceives() {
        MemoryTransport.Pair pair = MemoryTransport.pair();
        List<byte[]> atServer = frames();
        pair.server().onFrame(atServer::add);

        pair.client().send(new byte[] {1, 2, 3});

        assertTrue(pair.settle(TIMEOUT_MS), "the far end never came to rest");
        assertEquals(1, atServer.size());
        assertArrayEquals(new byte[] {1, 2, 3}, atServer.get(0));
    }

    @Test
    void aFrameIsNotDeliveredOnTheSendersThread() {
        MemoryTransport.Pair pair = MemoryTransport.pair();
        List<String> deliveredOn = new CopyOnWriteArrayList<>();
        pair.server().onFrame(frame -> deliveredOn.add(Thread.currentThread().getName()));

        pair.client().send(new byte[] {1});

        assertTrue(pair.settle(TIMEOUT_MS));
        assertEquals(1, deliveredOn.size());
        assertNotEquals(Thread.currentThread().getName(), deliveredOn.get(0),
                "decoding is the receiver's cost; billing it to whichever thread "
                        + "happened to call send is what the network thread exists to stop");
    }

    @Test
    void framesSentBeforeThePeerListensAreHeldInOrder() {
        MemoryTransport.Pair pair = MemoryTransport.pair();

        pair.client().send(new byte[] {1});
        pair.client().send(new byte[] {2});

        List<byte[]> atServer = frames();
        pair.server().onFrame(atServer::add);

        assertTrue(pair.settle(TIMEOUT_MS));
        assertEquals(2, atServer.size(),
                "a pair exists before both connections do; frames sent in that window "
                        + "must be held, as a socket holds bytes written before a read");
        assertArrayEquals(new byte[] {1}, atServer.get(0));
        assertArrayEquals(new byte[] {2}, atServer.get(1));
    }

    @Test
    void aFrameSentDuringTheFlushCannotOvertakeTheHeldOnes() {
        MemoryTransport.Pair pair = MemoryTransport.pair();
        pair.client().send(new byte[] {1});
        pair.client().send(new byte[] {2});

        List<Byte> order = new CopyOnWriteArrayList<>();
        pair.server().onFrame(frame -> {
            order.add(frame[0]);
            /* The far end answers the moment it hears the first frame. */
            if (frame[0] == 1) {
                pair.client().send(new byte[] {3});
            }
        });

        /*
         * Waits for the answer too, which a single barrier would not: the third frame
         * is posted by the handling of the first, so it is queued behind anything the
         * test had posted by then.
         */
        awaitCount(order, 3);
        assertEquals(List.of((byte) 1, (byte) 2, (byte) 3), order,
                "delivering a new frame directly while held ones are still draining "
                        + "reorders them, and arriving in order is what everything above "
                        + "a transport is entitled to assume");
    }

    @Test
    void theReceiverGetsACopy() {
        MemoryTransport.Pair pair = MemoryTransport.pair();
        List<byte[]> atServer = frames();
        pair.server().onFrame(atServer::add);

        byte[] frame = {7, 7, 7};
        pair.client().send(frame);
        frame[0] = 99;

        assertTrue(pair.settle(TIMEOUT_MS));
        assertEquals(7, atServer.get(0)[0],
                "sharing the array would make this the one transport where two sides "
                        + "share mutable state, which is a bug that only appears over a socket");
    }

    @Test
    void closingOneEndClosesBoth() {
        MemoryTransport.Pair pair = MemoryTransport.pair();
        pair.server().onFrame(frame -> { });

        pair.client().close();

        assertFalse(pair.client().isOpen());
        assertFalse(pair.server().isOpen(), "a peer going away is observable over a socket");
    }

    @Test
    void sendingAfterCloseIsDroppedRatherThanThrown() {
        MemoryTransport.Pair pair = MemoryTransport.pair();
        List<byte[]> atServer = frames();
        pair.server().onFrame(atServer::add);
        pair.client().close();

        pair.client().send(new byte[] {1});

        pair.settle(TIMEOUT_MS);
        assertTrue(atServer.isEmpty(),
                "a peer disconnecting between a caller's check and its send is ordinary");
    }

    // ===============================================================
    // Simulated latency
    // ===============================================================

    @Test
    void withNoLatencyDeliveryIsImmediate() {
        MemoryTransport.Pair pair = MemoryTransport.pair(NetworkLatency.NONE);
        List<byte[]> atServer = frames();
        pair.server().onFrame(atServer::add);

        pair.client().send(new byte[] {1});

        assertTrue(pair.settle(TIMEOUT_MS));
        assertEquals(1, atServer.size(), "NONE is the same zero-latency link as pair()");
    }

    @Test
    void aDelayedFrameHasNotArrivedByTheTimeSettleReturns() {
        MemoryTransport.Pair pair = MemoryTransport.pair(new NetworkLatency(200, 0));
        List<byte[]> atServer = frames();
        pair.server().onFrame(atServer::add);

        pair.client().send(new byte[] {1});

        assertTrue(pair.settle(TIMEOUT_MS));
        assertTrue(atServer.isEmpty(),
                "the send is still waiting on the shared scheduler; settle only "
                        + "covers what already reached a pump's queue");
        awaitCount(atServer, 1);
    }

    @Test
    void aDelayedFrameArrivesNoSoonerThanItsBaseLatency() {
        MemoryTransport.Pair pair = MemoryTransport.pair(new NetworkLatency(150, 0));
        List<byte[]> atServer = frames();
        pair.server().onFrame(atServer::add);

        long sentAt = System.nanoTime();
        pair.client().send(new byte[] {1});
        awaitCount(atServer, 1);
        long elapsedMs = (System.nanoTime() - sentAt) / 1_000_000L;

        assertTrue(elapsedMs >= 150,
                "delivered after " + elapsedMs + "ms, sooner than the 150ms it was held for");
    }

    // ===============================================================
    // The whole stack over it
    // ===============================================================

    @Test
    void anIntentReachesTheServerOnTheServersTick() {
        Loopback loopback = new Loopback();

        loopback.client.send(new PlayerInputSBPacket(
                1f, 0f, 0f, PlayerInputSBPacket.FLAG_SPRINT, 45f, 0f, 0, 7));
        loopback.settle();

        assertTrue(loopback.serverListener.inputs.isEmpty(),
                "arriving is not the same as being applied");

        assertEquals(1, loopback.server.tick(loopback.serverListener));
        assertEquals(7, loopback.serverListener.inputs.get(0).sequence());
        assertTrue(loopback.serverListener.inputs.get(0).has(PlayerInputSBPacket.FLAG_SPRINT));
    }

    @Test
    void theAnswerComesBackTheOtherWay() {
        Loopback loopback = new Loopback();

        loopback.server.send(new PlayerPositionCBPacket(1.5, 64.0, -2.5, 90f, 10f, 0, 0, 0, true, 7, 0L));
        loopback.server.send(new AddPlayerCBPacket(4, 5.0, 6.0, 7.0, 0f, 0f));
        loopback.server.send(new RemovePlayerCBPacket(4));
        loopback.settle();

        assertEquals(3, loopback.client.tick(loopback.clientListener));
        assertEquals(7, loopback.clientListener.positions.get(0).lastSequence());
        assertEquals(4, (int) loopback.clientListener.spawns.get(0)[0]);
        assertEquals(6.0, loopback.clientListener.spawns.get(0)[2]);
        assertEquals(4, loopback.clientListener.removals.get(0));
    }

    @Test
    void aFullExchangeCrossesInBothDirections() {
        Loopback loopback = new Loopback();

        loopback.client.send(new LodRequestSBPacket(1, 10, 20, 30));
        loopback.settle();
        loopback.server.tick(loopback.serverListener);

        /* What a server does with it: decide, then tell the client what happened. */
        assertEquals(1, loopback.serverListener.lodRequests.size());
        loopback.server.send(new AddPlayerCBPacket(1, 10.0, 20.0, 30.0, 0f, 0f));
        loopback.settle();
        loopback.client.tick(loopback.clientListener);

        assertEquals(1, loopback.clientListener.spawns.size());
        assertEquals(20.0, loopback.clientListener.spawns.get(0)[2]);
    }

    @Test
    void aPacketSentFromAnotherThreadStillArrivesOnTheTick() throws Exception {
        Loopback loopback = new Loopback();
        CountDownLatch sent = new CountDownLatch(1);

        Thread sender = new Thread(() -> {
            loopback.client.send(new PlayerInputSBPacket(0, 0, 0, 0, 0, 0, 0, 1));
            sent.countDown();
        }, "test-client-thread");
        sender.start();
        assertTrue(sent.await(5, TimeUnit.SECONDS));
        loopback.settle();

        assertTrue(loopback.serverListener.inputs.isEmpty(),
                "neither the sending thread nor the receiving side's network thread "
                        + "may reach a listener; only the tick may, which is the one "
                        + "thing a loopback can get wrong and a socket cannot");

        loopback.server.tick(loopback.serverListener);
        assertEquals(1, loopback.serverListener.inputs.size());
        assertEquals(Thread.currentThread().getName(),
                loopback.serverListener.handledOn.get(0));
    }

    @Test
    void closingOneConnectionIsSeenByTheOther() {
        Loopback loopback = new Loopback();

        loopback.client.close();

        assertFalse(loopback.client.isOpen());
        assertFalse(loopback.server.isOpen());
    }

    // ===============================================================
    // Fixtures
    // ===============================================================

    /** How long a test waits for the far end's thread before calling it a failure. */
    private static final long TIMEOUT_MS = 5_000;

    /** A frame list safe to read from the test thread while a pump writes it. */
    private static List<byte[]> frames() {
        return new CopyOnWriteArrayList<>();
    }

    /**
     * Waits for a list to reach a size, for the one case a single barrier cannot
     * cover: work posted by the work the barrier was waiting for.
     */
    private static void awaitCount(List<?> list, int expected) {
        long deadline = System.nanoTime() + TIMEOUT_MS * 1_000_000L;
        while (list.size() < expected && System.nanoTime() < deadline) {
            Thread.onSpinWait();
        }
        assertEquals(expected, list.size(), "the far end never delivered them all");
    }

    /** A client and a server connection, joined by a loopback pair and in play. */
    private static final class Loopback {

        private final MemoryTransport.Pair pair;
        private final Connection<RecordingClientContext> client;
        private final Connection<RecordingServerContext> server;
        private final RecordingClientContext clientListener = new RecordingClientContext();
        private final RecordingServerContext serverListener = new RecordingServerContext();

        /** Waits until both sides have handed over everything sent so far. */
        private void settle() {
            assertTrue(pair.settle(TIMEOUT_MS), "a side of the link never came to rest");
        }

        private Loopback() {
            MemoryTransport.Pair pair = MemoryTransport.pair();
            this.pair = pair;
            this.client = new Connection<>(pair.client(), PacketFlow.CLIENT_BOUND);
            this.server = new Connection<>(pair.server(), PacketFlow.SERVER_BOUND);
            client.setState(ConnectionState.PLAY);
            server.setState(ConnectionState.PLAY);
        }
    }

}
