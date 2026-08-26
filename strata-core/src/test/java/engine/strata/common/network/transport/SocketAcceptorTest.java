package engine.strata.common.network.transport;

import engine.strata.common.network.transport.SocketAcceptor;
import engine.strata.common.network.transport.SocketTransport;
import engine.strata.common.network.transport.Transport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// SocketAcceptorTest
// ===============================================================

/**
 * Covers the one thing a dedicated server does that an integrated one does not: waiting
 * for a connection without spending the tick on it.
 */
final class SocketAcceptorTest {

    private static final long TIMEOUT_MS = 5_000;

    private final List<SocketAcceptor> acceptors = new ArrayList<>();
    private final List<Transport> transports = new ArrayList<>();

    @AfterEach
    void closeEverything() {
        for (SocketAcceptor acceptor : acceptors) {
            acceptor.close();
        }
        for (Transport transport : transports) {
            transport.close();
        }
    }

    @Test
    void pollingBeforeAnybodyConnectsReturnsNothing() throws Exception {
        SocketAcceptor acceptor = acceptor();
        assertNull(acceptor.poll(), "nothing has connected, so the tick has nothing to take");
    }

    @Test
    void aConnectionArrivesWithoutAnybodyBlockingOnIt() throws Exception {
        SocketAcceptor acceptor = acceptor();
        connect(acceptor);

        assertNotNull(awaitConnection(acceptor));
        assertNull(acceptor.poll(), "one client connected, so there is one transport");
    }

    @Test
    void everyConnectionIsHandedOverAndNotJustTheFirst() throws Exception {
        SocketAcceptor acceptor = acceptor();

        /*
         * The limit on players is the server's to enforce, not the acceptor's — a
         * refusal has to reach the client over its own connection, which means the
         * connection has to be handed over first.
         */
        for (int i = 0; i < 3; i++) {
            connect(acceptor);
            assertNotNull(awaitConnection(acceptor));
        }
    }

    @Test
    void framesSentBeforeTheServerListensAreNotLost() throws Exception {
        SocketAcceptor acceptor = acceptor();
        SocketTransport client = connect(acceptor);
        client.onFrame(frame -> { });

        /*
         * Sent while the transport is still sitting in the queue: a tick or two passes
         * between a connection arriving and the server attaching a handler, and the
         * hello is already on the wire by then. The kernel's receive buffer is what
         * holds it, which is why the acceptor needs no queue of its own.
         */
        client.send(new byte[] {7, 7, 7});

        Transport accepted = awaitConnection(acceptor);
        List<byte[]> received = new CopyOnWriteArrayList<>();
        accepted.onFrame(received::add);

        awaitCount(received, 1);
        assertArrayEquals(new byte[] {7, 7, 7}, received.get(0));
    }

    @Test
    void closingDropsConnectionsNobodyTook() throws Exception {
        SocketAcceptor acceptor = acceptor();
        SocketTransport client = connect(acceptor);
        client.onFrame(frame -> { });
        awaitPending(acceptor);

        acceptor.close();

        /*
         * A queued transport the server never saw would leave its client waiting on a
         * connection nothing on this end remembers.
         */
        awaitClosed(client);
        assertFalse(client.isOpen(), "the client was never told the server had gone");
        assertEquals(0, acceptor.pending());
    }

    @Test
    void closingTwiceIsNotAnError() throws Exception {
        SocketAcceptor acceptor = acceptor();
        acceptor.close();
        acceptor.close();
    }

    // ===============================================================
    // Helpers
    // ===============================================================

    private SocketAcceptor acceptor() throws Exception {
        SocketAcceptor acceptor = SocketAcceptor.bind("127.0.0.1", 0);
        acceptors.add(acceptor);
        assertTrue(acceptor.port() > 0, "binding port 0 must report the port it was given");
        return acceptor;
    }

    private SocketTransport connect(SocketAcceptor acceptor) throws Exception {
        SocketTransport client = SocketTransport.connect("127.0.0.1", acceptor.port(), 2_000);
        transports.add(client);
        return client;
    }

    private Transport awaitConnection(SocketAcceptor acceptor) {
        Transport accepted = awaitAccepted(acceptor);
        transports.add(accepted);
        return accepted;
    }

    /** Waits until the accept thread has caught a connection, without taking it. */
    private static void awaitPending(SocketAcceptor acceptor) {
        long deadline = System.nanoTime() + TIMEOUT_MS * 1_000_000L;
        while (acceptor.pending() == 0 && System.nanoTime() < deadline) {
            Thread.onSpinWait();
        }
        assertEquals(1, acceptor.pending(), "nothing was accepted within " + TIMEOUT_MS + "ms");
    }

    private static Transport awaitAccepted(SocketAcceptor acceptor) {
        long deadline = System.nanoTime() + TIMEOUT_MS * 1_000_000L;
        while (System.nanoTime() < deadline) {
            Transport accepted = acceptor.poll();
            if (accepted != null) {
                return accepted;
            }
            Thread.onSpinWait();
        }
        throw new AssertionError("no connection was accepted within " + TIMEOUT_MS + "ms");
    }

    private static void awaitCount(List<byte[]> frames, int count) {
        long deadline = System.nanoTime() + TIMEOUT_MS * 1_000_000L;
        while (frames.size() < count && System.nanoTime() < deadline) {
            Thread.onSpinWait();
        }
        assertEquals(count, frames.size(), "frames did not arrive within " + TIMEOUT_MS + "ms");
    }

    private static void awaitClosed(Transport transport) {
        long deadline = System.nanoTime() + TIMEOUT_MS * 1_000_000L;
        while (transport.isOpen() && System.nanoTime() < deadline) {
            Thread.onSpinWait();
        }
    }
}
