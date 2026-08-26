package engine.strata.common.network.transport;

import engine.strata.common.util.CoreLogger;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

// ===============================================================
// SocketAcceptor
// ===============================================================

/**
 * Turns a blocking {@link SocketListener} into something a tick can ask.
 *
 * <p>Accepting blocks and the tick must not, so the wait happens on a thread of its own
 * that does one thing: accept, wrap, queue. It reads no frames &mdash; decoding belongs to
 * the receiver's own pump, and an accept thread that also read would put the first frames
 * of every connection on the wrong thread.
 *
 * <p>Connections may therefore sit in the queue for a tick or two before anyone takes
 * them. That costs nothing: bytes the client has already sent wait in the kernel's buffer
 * until a handler is attached.
 */
public final class SocketAcceptor implements AutoCloseable {

    private static final Logger LOG = CoreLogger.get(SocketAcceptor.class);

    private final SocketListener listener;
    private final Queue<SocketTransport> accepted = new ConcurrentLinkedQueue<>();

    private volatile boolean running = true;
    private Thread thread;

    private SocketAcceptor(SocketListener listener) {
        this.listener = listener;
    }

    /**
     * Binds and starts accepting.
     *
     * @param host the interface to bind, {@code "0.0.0.0"} for all of them.
     * @param port the port to listen on, or {@code 0} to be given a free one.
     * @return the acceptor, with its thread already running.
     * @throws IOException if the port could not be bound.
     */
    public static SocketAcceptor bind(String host, int port) throws IOException {
        SocketAcceptor acceptor = new SocketAcceptor(SocketListener.bind(host, port));
        acceptor.thread = new Thread(acceptor::acceptLoop, "StrataNetAccept");
        acceptor.thread.setDaemon(true);
        acceptor.thread.start();
        return acceptor;
    }

    /**
     * @return the next connection nobody has taken yet, or {@code null} if none has
     *         arrived. Call from the tick.
     */
    public Transport poll() {
        return accepted.poll();
    }

    /** @return the port actually bound, which is what a caller passing {@code 0} needs. */
    public int port() {
        return listener.port();
    }

    /**
     * @return how many connections have arrived and not been taken yet. A number that
     *         stays above zero means the tick has stopped draining, which is a stalled
     *         server rather than a busy one.
     */
    public int pending() {
        return accepted.size();
    }

    /**
     * Stops listening, and closes any connection that arrived but was never taken. Leaving
     * one queued would leave a client waiting on a server that has already forgotten it.
     */
    @Override
    public void close() {
        if (!running) {
            return;
        }
        running = false;
        // Closing the listener is what unblocks the thread sitting in accept().
        listener.close();

        SocketTransport untaken;
        while ((untaken = accepted.poll()) != null) {
            untaken.close();
        }
    }

    private void acceptLoop() {
        while (running) {
            try {
                accepted.add(listener.accept());
            } catch (IOException failed) {
                if (running) {
                    LOG.error("Could not accept a connection: {}",
                            failed.getMessage());
                }
                /*
                 * A failed accept on a listener that is still open would repeat forever at
                 * the speed of the loop, so this ends the thread either way. The socket is
                 * unusable in the cases that reach here — closed, or out of descriptors.
                 */
                return;
            }
        }
    }
}
