package engine.strata.loader.plugin;

import engine.strata.api.registry.Identifier;
import engine.strata.loader.StrataBootException;
import engine.strata.loader.util.StrataLogger;
import org.apache.logging.log4j.Logger;

import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;

/**
 * Combines a plugin's parsed {@link PluginMeta} with the on-disk {@link Path}
 * of its JAR, and provides a typed helper for invoking entrypoints reflectively.
 */
public final class PluginContainer {

    private static final Logger LOG = StrataLogger.get(PluginContainer.class);

    private final PluginMeta meta;
    private final Path       jarPath;

    /**
     * @param meta    the parsed plugin descriptor.
     * @param jarPath the absolute path to the plugin's JAR file.
     */
    public PluginContainer(PluginMeta meta, Path jarPath) {
        this.meta    = meta;
        this.jarPath = jarPath;
    }

    // ===============================================================
    // Accessors
    // ===============================================================

    /** @return the parsed {@link PluginMeta} for this plugin. */
    public PluginMeta meta() { return meta; }

    /** @return the absolute {@link Path} to this plugin's JAR file. */
    public Path jarPath()    { return jarPath; }

    /**
     * Returns this plugin's {@link Identifier} directly from its meta.
     * Equivalent to {@code meta().pluginId()}, provided for call-site convenience.
     *
     * @return the plugin's {@link Identifier}.
     */
    public Identifier id() { return meta.pluginId(); }

    // ===============================================================
    // Entrypoint Invocation
    // ===============================================================

    /**
     * Instantiates and invokes every entrypoint of type {@code T} declared for
     * the lifecycle stage that corresponds to {@code entrypointType}'s simple name.
     *
     * <p>Stage key derivation: {@code PreLaunchEntrypoint} → {@code "pre_launch"}.
     *
     * @param <T>            the entrypoint interface.
     * @param entrypointType the interface {@link Class}.
     * @param loader         the {@link ClassLoader} used for reflective instantiation.
     * @param invoker        a {@link Consumer} that calls the appropriate lifecycle method.
     * @throws StrataBootException if any entrypoint class is missing or throws during invocation.
     */
    public <T> void invokeEntrypoints(
            Class<T>    entrypointType,
            ClassLoader loader,
            Consumer<T> invoker
    ) {
        String       stage      = toStageKey(entrypointType.getSimpleName());
        List<String> classNames = meta.entrypoints().getOrDefault(stage, List.of());

        if (classNames.isEmpty()) {
            LOG.debug("[PluginContainer] - NoEntrypoints - Plugin '{}', stage '{}'.",
                id(), stage);
            return;
        }

        for (String className : classNames) {
            LOG.info("[PluginContainer] - Invoking - '{}' ({}) for plugin '{}'.",
                className, stage, id());
            try {
                @SuppressWarnings("unchecked")
                Class<? extends T> cls =
                    (Class<? extends T>) Class.forName(className, true, loader);
                T instance = cls.getDeclaredConstructor().newInstance();
                invoker.accept(instance);
            } catch (ClassNotFoundException e) {
                throw new StrataBootException(
                    "[PluginContainer] - Fatal - Entrypoint class not found: '"
                    + className + "' (plugin: " + id() + ")", e);
            } catch (Exception e) {
                throw new StrataBootException(
                    "[PluginContainer] - Fatal - Failed to invoke entrypoint '"
                    + className + "' (plugin: " + id() + ")", e);
            }
        }
    }

    // ===============================================================
    // Helpers
    // ===============================================================

    /**
     * Converts a simple class name such as {@code PreLaunchEntrypoint} to its
     * JSON stage key {@code "pre_launch"}.
     *
     * @param simpleName the {@link Class#getSimpleName()} of the entrypoint interface.
     * @return the snake_case stage key used in {@code strata.plugin.json}.
     */
    static String toStageKey(String simpleName) {
        String stripped = simpleName.replace("Entrypoint", "");
        return stripped
            .replaceAll("([A-Z])", "_$1")
            .toLowerCase()
            .replaceFirst("^_", "");
    }

    @Override
    public String toString() {
        return "PluginContainer{" + id() + " @ " + jarPath + "}";
    }
}
