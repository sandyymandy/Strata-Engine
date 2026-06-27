package dev.strata.core.entrypoint;

/**
 * Invoked during <b>Phase 1 – Boot</b>, before the engine's own classes are
 * loaded into the JVM.
 *
 * <p>Use this stage to:
 * <ul>
 *   <li>Register additional bytecode transformers.</li>
 *   <li>Modify system properties that influence later class loading.</li>
 * </ul>
 *
 * <p><b>Warning:</b> No engine or game APIs are available at this point.
 */
@FunctionalInterface
public interface PreLaunchEntrypoint extends PluginEntrypoint {

    /**
     * Called once, before the Mixin transformer chain is finalised and before
     * any engine Plugin classes are resolved.
     */
    void onPreLaunch();
}
