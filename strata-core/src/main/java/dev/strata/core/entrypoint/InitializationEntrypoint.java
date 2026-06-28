//==============================
// InitializationEntrypoint
//==============================
package dev.strata.core.entrypoint;

/*
 * Invoked during Phase 1 - Boot, after the full plugin graph has been loaded
 * and all Mixin transformers applied.
 *
 * This is the primary entrypoint for most plugins. Use it to:
 *   - Register items, blocks, and other content into engine Registries.
 *   - Subscribe to Event Bus callbacks.
 *   - Configure cross-plugin interoperability.
 */
@FunctionalInterface
public interface InitializationEntrypoint extends PluginEntrypoint {

    /* Called once per plugin, in dependency-resolved order. */
    void onInitialize();
}
