package engine.strata.api.environment;

// ===============================================================
// ServerType
// ===============================================================

/**
 * How a server is being hosted: inside a client process, or as a process of its own.
 *
 * <p>Distinct from {@link Environment}, which describes the <em>process</em>. A
 * singleplayer session is one JVM whose environment is {@link Environment#CLIENT} and
 * which hosts an {@link #INTEGRATED} server; a dedicated process is an environment of
 * {@link Environment#SERVER} hosting a {@link #DEDICATED} server. The two
 * are correlated but they are not the same fact, and only one of them belongs in
 * server code &mdash; a server should be asking what kind of server it is, not what
 * kind of process it happens to be sitting in.
 *
 * <h2>Differences are properties, not branches</h2>
 *
 * <p>The point of naming both kinds is to stop engine code reading
 * {@code if (integrated) … else …}. Every such branch is a decision about hosting
 * made at a call site that has no business knowing about hosting, and there is no
 * upper bound on how many of them accumulate &mdash; each one has to be found and
 * updated the day a third kind appears, or the day one of the two changes its mind.
 *
 * <p>So each genuine difference becomes a property here, and call sites ask for the
 * property they actually care about. {@code if (server.type().pausesWhenEmpty())}
 * says what the code depends on; {@code if (server.type() == INTEGRATED)} merely says
 * where it was first written.
 *
 * <p>The list below is short on purpose. It holds the differences that are real
 * today, and grows as more are found &mdash; but the rule is that a newly discovered
 * difference is added here rather than branched on at the site that discovered it.
 */
public enum ServerType {

    /**
     * Hosted inside a client process, for singleplayer.
     *
     * <p>Still a real server with real authority: singleplayer is multiplayer with one
     * player and a loopback connection, which is what keeps a whole class of
     * "works in singleplayer, broken in multiplayer" bug from existing.
     */
    INTEGRATED(true, false, true),

    /** A standalone headless process serving remote players. */
    DEDICATED(false, true, false);

    private final boolean sharesProcessWithClient;
    private final boolean ownsProcessLifetime;
    private final boolean pausesWhenEmpty;

    ServerType(boolean sharesProcessWithClient, boolean ownsProcessLifetime,
               boolean pausesWhenEmpty) {
        this.sharesProcessWithClient = sharesProcessWithClient;
        this.ownsProcessLifetime = ownsProcessLifetime;
        this.pausesWhenEmpty = pausesWhenEmpty;
    }

    // ===============================================================
    // Properties
    // ===============================================================

    /**
     * @return {@code true} if a client is running in the same JVM.
     *
     *         <p>What decides whether a connection can be a loopback rather than a
     *         socket, and whether stopping the server should tear the process down or
     *         hand control back to something still running.
     */
    public boolean sharesProcessWithClient() {
        return sharesProcessWithClient;
    }

    /**
     * @return {@code true} if the process exists to run this server, so stopping it
     *         ends the process. An integrated server stopping returns the player to a
     *         menu instead.
     */
    public boolean ownsProcessLifetime() {
        return ownsProcessLifetime;
    }

    /**
     * @return {@code true} if the world should stop advancing when no player is
     *         active.
     *
     *         <p>Singleplayer pauses because the one player has opened a menu and
     *         expects the world to wait. A dedicated server keeps ticking with nobody
     *         connected, because furnaces and crops are supposed to continue.
     */
    public boolean pausesWhenEmpty() {
        return pausesWhenEmpty;
    }

    /**
     * @return the environment a server of this kind runs in. Derived rather than
     *         stored, since the relationship is fixed: an integrated server is by
     *         definition inside a client.
     */
    public Environment environment() {
        return sharesProcessWithClient ? Environment.CLIENT : Environment.SERVER;
    }
}
