package engine.strata.loader.plugin;

import engine.strata.api.registry.Identifier;
import engine.strata.loader.StrataBootException;
import engine.strata.loader.util.StrataLogger;
import org.apache.logging.log4j.Logger;

import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;

/**
 * Combines a plugin's parsed {@link PluginMeta} with the source of its classes,
 * and provides a typed helper for invoking entrypoints reflectively.
 *
 * <p>A plugin is either <b>jar-backed</b> (the normal case &mdash; a
 * {@code .jar} in the instance {@code /plugins} directory) or <b>built-in</b>
 * (loaded from the application classpath). The built-in path is how the base
 * plugin ships: in production it is a jar placed next to the loader and added to
 * the classpath, and in developer mode it is simply the {@code strata-core}
 * classes already on the classpath. A built-in plugin has no {@link #jarPath()}.
 */
public final class PluginContainer {

    private static final Logger LOG = StrataLogger.get(PluginContainer.class);

    private final PluginMeta meta;
    private final Path       jarPath;
    private final boolean    builtin;

    /**
     * Creates a jar-backed plugin container.
     *
     * @param meta    the parsed plugin descriptor.
     * @param jarPath the absolute path to the plugin's JAR file.
     */
    public PluginContainer(PluginMeta meta, Path jarPath) {
        this.meta    = meta;
        this.jarPath = jarPath;
        this.builtin = false;
    }

    private PluginContainer(PluginMeta meta) {
        this.meta    = meta;
        this.jarPath = null;
        this.builtin = true;
    }

    /**
     * Creates a built-in, classpath-backed plugin container with no backing jar.
     *
     * @param meta the parsed plugin descriptor read from the classpath.
     * @return a built-in plugin container.
     */
    public static PluginContainer builtin(PluginMeta meta) {
        return new PluginContainer(meta);
    }

    // ===============================================================
    // Accessors
    // ===============================================================

    /** @return the parsed {@link PluginMeta} for this plugin. */
    public PluginMeta meta() { return meta; }

    /** @return the absolute {@link Path} to this plugin's JAR, or {@code null} if built-in. */
    public Path jarPath()    { return jarPath; }

    /** @return {@code true} if this plugin is loaded from the classpath rather than a jar. */
    public boolean isBuiltin() { return builtin; }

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
