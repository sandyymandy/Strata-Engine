package engine.strata.api.plugin;

/**
 * One entrypoint instance and the plugin that provided it.
 *
 * <p>The provider is half the value: when an entrypoint throws, or contributes something
 * that turns out to be wrong, the question is always which addon it came from, and an
 * instance on its own cannot answer that.
 *
 * @param <T>      the type the entrypoint key is declared to produce.
 * @param provider the plugin whose descriptor named the class.
 * @param instance the constructed entrypoint.
 */
public record EntrypointHandle<T>(PluginInfo provider, T instance) {
}
