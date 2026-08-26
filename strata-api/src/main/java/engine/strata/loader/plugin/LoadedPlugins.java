package engine.strata.loader.plugin;

import engine.strata.api.plugin.EntrypointHandle;
import engine.strata.api.plugin.PluginInfo;
import engine.strata.api.plugin.PluginQuery;
import engine.strata.api.registry.Identifier;
import engine.strata.api.version.Version;
import engine.strata.loader.StrataBootException;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

// ===============================================================
// LoadedPlugins
// ===============================================================

/**
 * The loader's answer to {@link engine.strata.api.plugin.Plugins}: what resolved, in load
 * order, as read-only {@link PluginInfo}.
 *
 * <p>Built once the dependency graph has resolved, so the picture it presents is final —
 * there is no moment at which an addon can see half of it.
 */
public final class LoadedPlugins implements PluginQuery {

    private final Map<Identifier, PluginInfo>      infoById = new LinkedHashMap<>();
    private final Map<Identifier, PluginContainer> byId     = new LinkedHashMap<>();
    private final Map<String, List<?>>             entrypointCache = new LinkedHashMap<>();

    private final boolean     development;
    private final ClassLoader loader;

    /**
     * @param ordered     the resolved plugins, in load order.
     * @param development whether the engine is running from a development checkout.
     * @param loader      the loader entrypoint classes are constructed through, which is
     *                    the Knot loader so that entrypoints are transformed like
     *                    anything else.
     */
    public LoadedPlugins(List<PluginContainer> ordered, boolean development, ClassLoader loader) {
        this.development = development;
        this.loader      = loader;
        for (PluginContainer plugin : ordered) {
            infoById.put(plugin.id(), toInfo(plugin));
            byId.put(plugin.id(), plugin);
        }
    }

    // ===============================================================
    // PluginQuery
    // ===============================================================

    @Override
    public Collection<PluginInfo> plugins() {
        return Collections.unmodifiableCollection(infoById.values());
    }

    @Override
    public Optional<PluginInfo> plugin(Identifier id) {
        return Optional.ofNullable(infoById.get(id));
    }

    @Override
    public boolean development() {
        return development;
    }

    /**
     * Constructs every class declared under {@code key}, once, and remembers them.
     *
     * <p>The cache is what makes this safe to call from anywhere: an extension point is
     * usually consulted by whoever declared it, from somewhere that runs more than once,
     * and a fresh set of instances per call would silently give each caller a different
     * object to register against.
     */
    @Override
    public <T> List<EntrypointHandle<T>> entrypoints(String key, Class<T> type) {
        List<?> cached = entrypointCache.get(key);
        if (cached != null) {
            return castHandles(cached, key, type);
        }

        List<EntrypointHandle<T>> handles = new ArrayList<>();
        for (PluginContainer plugin : byId.values()) {
            for (String className : plugin.meta().entrypoints().getOrDefault(key, List.of())) {
                handles.add(new EntrypointHandle<>(
                        infoById.get(plugin.id()), construct(className, type, plugin, key)));
            }
        }

        List<EntrypointHandle<T>> unmodifiable = Collections.unmodifiableList(handles);
        entrypointCache.put(key, unmodifiable);
        return unmodifiable;
    }

    // ===============================================================
    // Construction
    // ===============================================================

    private <T> T construct(String className, Class<T> type,
                            PluginContainer plugin, String key) {
        try {
            Class<?> declared = Class.forName(className, true, loader);
            if (!type.isAssignableFrom(declared)) {
                throw new StrataBootException(
                    "Plugin '" + plugin.id() + "' declares '" + className + "' under "
                    + "entrypoint '" + key + "', which expects "
                    + type.getName() + "; that class does not implement it.");
            }
            return type.cast(declared.getDeclaredConstructor().newInstance());
        } catch (StrataBootException already) {
            throw already;
        } catch (ClassNotFoundException missing) {
            throw new StrataBootException(
                "Entrypoint class '" + className + "' declared by plugin '"
                + plugin.id() + "' under '" + key + "' was not found.", missing);
        } catch (Exception failed) {
            throw new StrataBootException(
                "Could not construct entrypoint '" + className + "' declared by plugin '"
                + plugin.id() + "' under '" + key + "'.", failed);
        }
    }

    /**
     * The cache is keyed by entrypoint key alone, so a second caller asking for a
     * different type is asking about the same instances under a different name. The
     * mismatch is theirs to hear about rather than something to paper over by building a
     * second set.
     */
    private <T> List<EntrypointHandle<T>> castHandles(List<?> cached, String key, Class<T> type) {
        for (Object handle : cached) {
            Object instance = ((EntrypointHandle<?>) handle).instance();
            if (!type.isInstance(instance)) {
                throw new StrataBootException(
                    "Entrypoint '" + key + "' was already resolved as "
                    + instance.getClass().getName() + ", which is not a "
                    + type.getName() + ". One key names one type.");
            }
        }
        @SuppressWarnings("unchecked")
        List<EntrypointHandle<T>> typed = (List<EntrypointHandle<T>>) cached;
        return typed;
    }

    private static PluginInfo toInfo(PluginContainer plugin) {
        PluginMeta meta = plugin.meta();
        return new PluginInfo(
                meta.pluginId(),
                meta.name(),
                Version.parse(meta.version()),
                meta.description(),
                meta.authors(),
                meta.license(),
                meta.contact(),
                meta.icon(),
                meta.custom(),
                plugin.isBuiltin());
    }
}
