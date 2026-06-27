package dev.strata.core.entrypoint;

/**
 * Invoked during <b>Phase 1 – Boot</b>, after the full plugin graph has been
 * loaded and all Mixin transformers applied.
 *
 * <p>This is the primary entrypoint for most plugins.  Use it to:
 * <ul>
 *   <li>Register items, blocks, and other content into engine Registries.</li>
 *   <li>Subscribe to Event Bus callbacks.</li>
 *   <li>Configure cross-plugin interoperability.</li>
 * </ul>
 */
@FunctionalInterface
public interface InitializationEntrypoint extends PluginEntrypoint {

    /**
     * Called once per plugin, in dependency-resolved order.
     */
    void onInitialize();
}
