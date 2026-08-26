package engine.strata.api.entrypoint;

/**
 * Invoked once at the end of <b>Phase 1 – Boot</b>, on a headless server only, and never
 * alongside {@link ClientEntrypoint} &mdash; a process is one or the other.
 *
 * <p>The counterpart of the client stage: the base plugin opens its world, binds a
 * listener and ticks until told to stop. Nothing windowing, rendering or input-related is
 * reachable from here, which is the whole reason the stage is separate rather than a
 * branch inside the client one.
 */
@FunctionalInterface
public interface ServerEntrypoint extends PluginEntrypoint {

    /**
     * Called once, on a headless server, after initialization completes.
     * Implementations return when the server stops, which ends the process.
     */
    void onServerInitialize();
}
