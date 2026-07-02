package engine.strata.api.entrypoint;

import engine.strata.api.registry.Registry;

/**
 * Invoked during <b>Phase 1 – Boot</b>, after the full plugin graph has been
 * loaded and all Mixin transformers applied.
 *
 * <p>This is the primary entrypoint for most plugins. Use it to register
 * content into engine {@link Registry Registries},
 * subscribe to Event Bus callbacks, and configure cross-plugin interoperability.
 */
@FunctionalInterface
public interface InitializationEntrypoint extends PluginEntrypoint {

    /**
     * Called once per plugin, in dependency-resolved (topological) order.
     */
    void onInitialize();
}
