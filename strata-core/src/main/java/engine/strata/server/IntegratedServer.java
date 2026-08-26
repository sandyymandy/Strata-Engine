package engine.strata.server;

import engine.strata.api.environment.ServerType;
import engine.strata.common.network.transport.Transport;
import engine.strata.common.util.CoreLogger;
import org.apache.logging.log4j.Logger;

// ===============================================================
// IntegratedServer
// ===============================================================

/**
 * A server hosted inside a client, for one player.
 *
 * <p>It is a real server, and almost none of it is here. {@link Server} owns the world,
 * the thread, the tick, the sessions and everything done for a connected player;
 * {@link PlayerSession} owns serving one of them. What is left for this class is the one
 * thing that is genuinely different about being integrated: its player arrives on a
 * loopback that already exists, rather than on a socket it has to wait for.
 *
 * <p>That is the whole subclass, and deliberately. A dedicated server differs from this
 * one in how connections arrive and in nothing else, so anything it would also need
 * belongs in {@link Server} rather than being written twice and left to drift apart.
 *
 * <p>Being integrated is where it is hosted rather than what it is, which is why that
 * fact lives in {@link ServerType} as properties and not in branches through the code.
 */
public final class IntegratedServer extends Server {

    private static final Logger LOG = CoreLogger.get(IntegratedServer.class);

    /**
     * The client's link, held until the first tick takes it.
     *
     * <p>Nulled once accepted, which is also what makes {@link #acceptConnections}
     * a one-shot: there is no second connection coming, because nothing is listening
     * for one.
     */
    private Transport pending;

    /**
     * Opens the world and prepares a server around it. Nothing ticks until
     * {@link #start}.
     *
     * @param worldName the world to open, which is also its folder under saves.
     * @param seed      the seed to use if no world exists there yet.
     * @param transport the server's end of the link to its player.
     */
    public IntegratedServer(String worldName, long seed, Transport transport) {
        super(ServerType.INTEGRATED, worldName, seed);
        this.pending = transport;
    }

    @Override
    protected String threadName() {
        return "StrataIntegratedServer";
    }

    /**
     * Takes the one connection it was constructed with and then never again. The
     * client is already on the other end before either object exists, so there is
     * nothing to accept and nothing to wait for &mdash; which is exactly the part a
     * dedicated server has to do properly.
     */
    @Override
    protected void acceptConnections() {
        if (pending == null) {
            return;
        }
        accept(pending);
        pending = null;
        LOG.debug("Local client session opened");
    }
}
