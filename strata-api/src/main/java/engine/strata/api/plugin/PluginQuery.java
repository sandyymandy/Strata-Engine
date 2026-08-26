package engine.strata.api.plugin;

import engine.strata.api.registry.Identifier;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * What the loader installs behind {@link Plugins}.
 *
 * <p>Addons call the static methods on {@code Plugins}; this interface exists so the
 * answers can come from the loader without the API naming a loader type, the same way
 * {@code ResourceProvider} lets the loader reach the core's resource system.
 */
public interface PluginQuery {

    /** @return every loaded plugin, in load order. */
    Collection<PluginInfo> plugins();

    /** @return the plugin with this id, or empty if nothing loaded it. */
    Optional<PluginInfo> plugin(Identifier id);

    /** @return {@code true} when the engine is running from a development checkout. */
    boolean development();

    /**
     * Constructs, once per key, every class declared under an entrypoint key.
     *
     * @param <T>  the type the key is declared to produce.
     * @param key  the entrypoint key, such as a stage name or an addon's own extension
     *             point.
     * @param type the interface each declared class must implement.
     * @return one handle per declared class, in plugin load order.
     */
    <T> List<EntrypointHandle<T>> entrypoints(String key, Class<T> type);
}
