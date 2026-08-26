package engine.strata.common.network.transport;

import engine.strata.common.util.CoreLogger;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;

// ===============================================================
// SocketListener
// ===============================================================

/**
 * Waits for a client to connect, and hands back the transport to talk to it over.
 *
 * <p>Deliberately small: bind, accept one, hand back a transport. It has no accept loop
 * and no idea what a player is, because blocking is the whole of what it does and a tick
 * may not block. {@link SocketAcceptor} is the layer that owns the thread and the queue,
 * and keeping the two apart is what lets a test drive a blocking accept directly.
 *
 * <p>Bound to the loopback address by default rather than to every interface. A server
 * that listens on all interfaces the moment it starts is a decision about exposure, and
 * it should be made by whoever runs it rather than inherited from a default.
 */
public final class SocketListener implements AutoCloseable {

    private static final Logger LOG = CoreLogger.get(SocketListener.class);

    private final ServerSocket serverSocket;

    private SocketListener(ServerSocket serverSocket) {
        this.serverSocket = serverSocket;
    }

    /**
     * Binds a port on the loopback interface.
     *
     * @param port the port to listen on, or {@code 0} to be given a free one.
     * @return the bound listener.
     * @throws IOException if the port could not be bound.
     */
    public static SocketListener bind(int port) throws IOException {
        return bind("127.0.0.1", port);
    }

    /**
     * Binds a port on a named interface.
     *
     * @param host the interface to bind, {@code "0.0.0.0"} for all of them.
     * @param port the port to listen on, or {@code 0} to be given a free one.
     * @return the bound listener.
     * @throws IOException if the port could not be bound.
     */
    public static SocketListener bind(String host, int port) throws IOException {
        ServerSocket serverSocket = new ServerSocket();
        serverSocket.setReuseAddress(true);
        serverSocket.bind(new InetSocketAddress(host, port));
        LOG.info("Listening on port {}", serverSocket.getLocalPort());
        return new SocketListener(serverSocket);
    }

    /**
     * Waits for one client and wraps it.
     *
     * @return the transport to speak to that client over.
     * @throws IOException if accepting failed, including because this listener was closed.
     */
    public SocketTransport accept() throws IOException {
        Socket accepted = serverSocket.accept();
        return SocketTransport.accepted(accepted);
    }

    /** @return the port actually bound, which is what a caller passing {@code 0} needs. */
    public int port() {
        return serverSocket.getLocalPort();
    }

    /**
     * Stops listening. Does not close connections already accepted &mdash; those are
     * transports now, and outlive the thing that introduced them.
     */
    @Override
    public void close() {
        try {
            serverSocket.close();
        } catch (IOException ignored) {
            /* Closing a listener that is already unusable changes nothing. */
        }
    }
}
