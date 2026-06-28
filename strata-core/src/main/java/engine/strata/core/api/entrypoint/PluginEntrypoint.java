package engine.strata.core.api.entrypoint;

/**
 * Base marker interface for all plugin entrypoints.
 *
 * <p>Plugin authors implement one of the typed sub-interfaces
 * ({@link PreLaunchEntrypoint}, {@link InitializationEntrypoint}) and declare
 * them inside their {@code strata.plugin.json}. The Loader discovers these at
 * boot time and invokes them in DAG-resolved order.
 */
public interface PluginEntrypoint {
    // Marker — see typed sub-interfaces for lifecycle contracts.
}
