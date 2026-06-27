package dev.strata.loader.plugin;

import dev.strata.loader.StrataBootException;
import dev.strata.loader.util.StrataLogger;
import org.apache.logging.log4j.Logger;

import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;

/**
 * Combines a plugin's parsed {@link PluginMeta} with the on-disk {@link Path}
 * of its JAR and provides a typed helper for invoking entrypoints.
 */
public final class PluginContainer {

    private static final Logger LOG = StrataLogger.get(PluginContainer.class);

    private final PluginMeta meta;
    private final Path jarPath;

    public PluginContainer(PluginMeta meta, Path jarPath) {
        this.meta = meta;
        this.jarPath = jarPath;
    }

    public PluginMeta meta() {
        return meta;
    }

    public Path jarPath() {
        return jarPath;
    }

    /**
     * Instantiates and invokes every entrypoint of type {@code T} declared
     * for the given lifecycle stage.
     *
     * <p>The stage key is derived from the simple name of {@code entrypointType}
     * converted to snake_case (e.g. {@code PreLaunchEntrypoint} →
     * {@code "pre_launch"}).  Plugins must use the same key in their JSON.
     *
     * @param <T>            the entrypoint interface.
     * @param entrypointType the interface class.
     * @param loader         the class loader to use for reflective instantiation.
     * @param invoker        a consumer that calls the appropriate lifecycle method.
     */
    public <T> void invokeEntrypoints(
            Class<T> entrypointType,
            ClassLoader loader,
            Consumer<T> invoker
    ) {
        String stage = toStageKey(entrypointType.getSimpleName());
        List<String> classNames = meta.entrypoints().getOrDefault(stage, List.of());

        if (classNames.isEmpty()) {
            LOG.debug("[Plugin] '{}' has no entrypoints for stage '{}'.", meta.id(), stage);
            return;
        }

        for (String className : classNames) {
            LOG.info("[Plugin] Invoking entrypoint '{}' ({}) for plugin '{}'.",
                    className, stage, meta.id());
            try {
                @SuppressWarnings("unchecked")
                Class<? extends T> cls =
                        (Class<? extends T>) Class.forName(className, true, loader);
                T instance = cls.getDeclaredConstructor().newInstance();
                invoker.accept(instance);
            } catch (ClassNotFoundException e) {
                throw new StrataBootException(
                        "Entrypoint class not found: '" + className
                                + "' (plugin: " + meta.id() + ")", e);
            } catch (Exception e) {
                throw new StrataBootException(
                        "Failed to invoke entrypoint '" + className
                                + "' (plugin: " + meta.id() + ")", e);
            }
        }
    }

    // -------------------------------------------------------------------------

    /**
     * Converts a simple class name like {@code PreLaunchEntrypoint} to its
     * JSON stage key {@code "pre_launch"}.
     */
    static String toStageKey(String simpleName) {
        // Strip "Entrypoint" suffix, insert underscores before capitals
        String stripped = simpleName.replace("Entrypoint", "");
        return stripped
                .replaceAll("([A-Z])", "_$1")
                .toLowerCase()
                .replaceFirst("^_", "");
    }

    @Override
    public String toString() {
        return "PluginContainer{" + meta.id() + " @ " + jarPath + "}";
    }
}
