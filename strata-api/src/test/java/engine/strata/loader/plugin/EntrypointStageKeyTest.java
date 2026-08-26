package engine.strata.loader.plugin;

import engine.strata.api.entrypoint.ClientEntrypoint;
import engine.strata.api.entrypoint.InitializationEntrypoint;
import engine.strata.api.entrypoint.PreLaunchEntrypoint;
import engine.strata.api.entrypoint.ServerEntrypoint;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

// ===============================================================
// EntrypointStageKeyTest
// ===============================================================

/**
 * Pins the manifest key each entrypoint interface derives to.
 *
 * <p>One end of this is a Java type and the other is a string in somebody's
 * {@code strata.plugin.json}, joined by a regex over the class name. Nothing checks it:
 * a stage whose key changed fires no entrypoints at all, and a plugin that declared the
 * old key looks like a plugin that declared none.
 */
final class EntrypointStageKeyTest {

    @Test
    void everyEntrypointDerivesTheKeyPluginsAlreadyDeclare() {
        assertEquals("pre_launch", PluginContainer.toStageKey(
                PreLaunchEntrypoint.class.getSimpleName()));
        assertEquals("initialization", PluginContainer.toStageKey(
                InitializationEntrypoint.class.getSimpleName()));
        assertEquals("client", PluginContainer.toStageKey(
                ClientEntrypoint.class.getSimpleName()));
        assertEquals("server", PluginContainer.toStageKey(
                ServerEntrypoint.class.getSimpleName()));
    }
}
