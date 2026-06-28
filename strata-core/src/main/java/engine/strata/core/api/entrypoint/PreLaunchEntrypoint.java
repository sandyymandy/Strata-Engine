package engine.strata.core.api.entrypoint;

/**
 * Invoked during <b>Phase 1 – Boot</b>, before the engine's own classes are
 * loaded into the JVM.
 *
 * <p>Use this stage to register additional bytecode transformers or modify
 * system properties that influence later class loading.
 *
 * <p><b>Warning:</b> No engine or game APIs are available at this point.
 */
@FunctionalInterface
public interface PreLaunchEntrypoint extends PluginEntrypoint {

    /**
     * Called once, before the Mixin transformer chain is finalised and before
     * any engine plugin classes are resolved.
     */
    void onPreLaunch();
}
