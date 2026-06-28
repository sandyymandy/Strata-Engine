//==============================
// PluginEntrypoint
//==============================
package dev.strata.core.entrypoint;

/*
 * Base marker interface for all plugin entrypoints.
 *
 * Plugin authors implement one of the typed sub-interfaces
 * (PreLaunchEntrypoint, InitializationEntrypoint, etc.) and declare them
 * inside their strata.plugin.json. The Loader discovers these at boot time
 * and invokes them in DAG-resolved order.
 */
public interface PluginEntrypoint {
    // Marker — see typed sub-interfaces for lifecycle contracts.
}
