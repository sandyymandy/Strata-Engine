package engine.strata.server;

import engine.strata.api.environment.ServerType;
import engine.strata.common.network.transport.SocketAcceptor;
import engine.strata.common.network.transport.Transport;
import engine.strata.common.util.CoreLogger;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.io.UncheckedIOException;

// ===============================================================
// DedicatedServer
// ===============================================================

/**
 * A server running as a process of its own, players arriving over sockets.
 *
 * <p>It is the same size as {@link IntegratedServer} and for the same reason: everything
 * a server does for a connected player is in {@link Server} and {@link PlayerSession}, and
 * the two kinds differ only in how a connection turns up. That claim has been made since
 * the integrated case was written; this is the class that checks it.
 *
 * <p>Accepting is where the difference lives. A listener blocks and the tick may not, so
 * the wait happens on {@link SocketAcceptor}'s thread and the tick drains what it caught —
 * as many as arrived, since everything a session is served is now routed to the session
 * that asked for it.
 */
public final class DedicatedServer extends Server {

    private static final Logger LOG = CoreLogger.get(DedicatedServer.class);

    private final String host;
    private final int port;

    private SocketAcceptor acceptor;

    /**
     * Opens the world and prepares a server around it. Nothing binds or ticks until
     * {@link #start}.
     *
     * @param config where to listen, which world, and the seed if it is new.
     */
    public DedicatedServer(ServerConfig config) {
        super(ServerType.DEDICATED, config.worldName(), config.seed());
        this.host = config.host();
        this.port = config.port();
    }

    @Override
    protected String threadName() {
        return "StrataDedicatedServer";
    }

    /**
     * Binds before the tick thread starts, so a port already in use is a failure to start
     * rather than a server that appears to run and accepts nobody.
     */
    @Override
    protected void onStarted() {
        try {
            this.acceptor = SocketAcceptor.bind(host, port);
        } catch (IOException failed) {
            throw new UncheckedIOException(
                    "Could not listen on " + host + ":" + port
                            + " (" + failed.getMessage() + ")", failed);
        }
        LOG.info("Listening on {}:{}", host, acceptor.port());
    }

    @Override
    protected void onStopping() {
        if (acceptor != null) {
            acceptor.close();
        }
    }

    @Override
    protected void acceptConnections() {
        if (acceptor == null) {
            return;
        }
        Transport arrived;
        while ((arrived = acceptor.poll()) != null) {
            accept(arrived);
            LOG.info("A client connected");
        }
    }

    /** @return the port actually bound, which is what a config asking for {@code 0} needs. */
    public int port() {
        return acceptor == null ? port : acceptor.port();
    }
}
