//==============================
// PreLaunchEntrypoint
//==============================
package dev.strata.core.entrypoint;

/*
 * Invoked during Phase 1 - Boot, before the engine's own classes are loaded
 * into the JVM.
 *
 * Use this stage to:
 *   - Register additional bytecode transformers.
 *   - Modify system properties that influence later class loading.
 *
 * Warning: No engine or game APIs are available at this point.
 */
@FunctionalInterface
public interface PreLaunchEntrypoint extends PluginEntrypoint {

    /* Called once, before the Mixin transformer chain is finalised and before
     * any engine Plugin classes are resolved. */
    void onPreLaunch();
}
