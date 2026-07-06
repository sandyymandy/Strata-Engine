package engine.strata.api.entrypoint;

/**
 * Invoked once at the end of <b>Phase 1 – Boot</b>, after every plugin's
 * {@link InitializationEntrypoint} has run and all registries are frozen, on the
 * client side only.
 *
 * <p>This is where a plugin that owns a client presence &mdash; most notably the
 * built-in base plugin &mdash; creates its window, world, and render systems and
 * enters the main loop. It is the direct analogue of the launcher-driven client
 * boot in the original engine: the loader fires this stage and the base plugin's
 * implementation stands up the client and runs until the window closes.
 *
 * <p>A dedicated server launch never fires this stage, keeping all client-only
 * systems (windowing, rendering, input) out of the server code path.
 */
@FunctionalInterface
public interface ClientEntrypoint extends PluginEntrypoint {

    /**
     * Called once, on the client, after initialization completes. Implementations
     * that enter a blocking main loop here return only when the client shuts down.
     */
    void onClientInitialize();
}
