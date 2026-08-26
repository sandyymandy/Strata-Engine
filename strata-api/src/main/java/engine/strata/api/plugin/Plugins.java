package engine.strata.api.plugin;

import engine.strata.api.registry.Identifier;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

// ===============================================================
// Plugins
// ===============================================================

/**
 * What is loaded, and what it says about itself.
 *
 * <p>This is how a <b>soft dependency</b> is expressed. A hard dependency goes in
 * {@code "depends"} and the boot fails without it; everything else asks here:
 *
 * <pre>{@code
 * if (Plugins.isLoaded(Identifier.of("someaddon:main"))) {
 *     SomeAddonBridge.register();
 * }
 * }</pre>
 *
 * <p>The class the check guards must not be loaded when the answer is no &mdash; a
 * reference to a missing class fails when the enclosing class is verified, not when the
 * branch runs, so the guard belongs at the boundary of a separate class rather than
 * around a field of the one asking.
 *
 * <p>Installed by the loader once the dependency graph has resolved and before the first
 * entrypoint runs, so an entrypoint may ask. Asking earlier throws rather than answering
 * with a half-built picture.
 */
public final class Plugins {

    private static volatile PluginQuery query;

    private Plugins() {
    }

    // ===============================================================
    // Installation
    // ===============================================================

    /**
     * Publishes the loader's view of what is loaded. Called once during boot.
     *
     * @param loaded the query implementation.
     * @throws IllegalStateException if a different one was already installed, which would
     *                               mean two answers to the same question.
     */
    public static void install(PluginQuery loaded) {
        if (loaded == null) {
            throw new IllegalArgumentException("Plugins.install requires a query");
        }
        PluginQuery existing = query;
        if (existing != null && existing != loaded) {
            throw new IllegalStateException(
                    "The loaded plugins are already published; installing a second view "
                    + "would give two answers to the same question");
        }
        query = loaded;
    }

    /** @return {@code true} once the loader has published what is loaded. */
    public static boolean isInstalled() {
        return query != null;
    }

    // ===============================================================
    // Query
    // ===============================================================

    /** @return {@code true} if a plugin with this id is loaded. */
    public static boolean isLoaded(Identifier id) {
        return get().plugin(id).isPresent();
    }

    /** @return the plugin with this id, or empty if nothing loaded it. */
    public static Optional<PluginInfo> find(Identifier id) {
        return get().plugin(id);
    }

    /** @return every loaded plugin, in load order. */
    public static Collection<PluginInfo> all() {
        return get().plugins();
    }

    /**
     * @return {@code true} when the engine is running from a development checkout rather
     *         than a packaged instance. Use it to enable a diagnostic, never to change
     *         behaviour a player would see.
     */
    public static boolean isDevelopment() {
        return get().development();
    }

    /**
     * Every implementation of an entrypoint key, across every loaded plugin.
     *
     * <p>The four lifecycle stages are fired by the loader and need no call here. This is
     * for a key an addon <em>declares itself</em>, so other addons can extend it:
     *
     * <pre>{@code
     * // in some other addon's strata.plugin.json
     * "entrypoints": { "myaddon:api": [ "com.example.Extension" ] }
     *
     * for (EntrypointHandle<MyApi> handle : Plugins.entrypoints("myaddon:api", MyApi.class)) {
     *     handle.instance().extend(this);
     * }
     * }</pre>
     *
     * <p>Instances are constructed once per key and reused, so asking twice does not build
     * a second set.
     *
     * @param <T>  the type the key produces.
     * @param key  the entrypoint key.
     * @param type the interface each declared class must implement.
     * @return one handle per declared class, in plugin load order.
     */
    public static <T> List<EntrypointHandle<T>> entrypoints(String key, Class<T> type) {
        return get().entrypoints(key, type);
    }

    private static PluginQuery get() {
        PluginQuery loaded = query;
        if (loaded == null) {
            throw new IllegalStateException(
                    "What is loaded was asked for before the loader published it. It is "
                    + "settled once the dependency graph resolves and before the first "
                    + "entrypoint runs; asking sooner means asking from a static initialiser.");
        }
        return loaded;
    }
}
