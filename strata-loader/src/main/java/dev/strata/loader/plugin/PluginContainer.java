//==============================
// PluginContainer
//==============================
package dev.strata.loader.plugin;

import dev.strata.loader.StrataBootException;
import dev.strata.loader.util.StrataLogger;
import org.apache.logging.log4j.Logger;

import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;

/*
 * Combines a plugin's parsed PluginMeta with the on-disk Path of its JAR
 * and provides a typed helper for invoking entrypoints reflectively.
 */
public final class PluginContainer {

    private static final Logger LOG = StrataLogger.get(PluginContainer.class);

    private final PluginMeta meta;
    private final Path       jarPath;

    public PluginContainer(PluginMeta meta, Path jarPath) {
        this.meta    = meta;
        this.jarPath = jarPath;
    }

    //==============================
    // Accessors
    //==============================

    public PluginMeta meta()    { return meta; }
    public Path       jarPath() { return jarPath; }

    //==============================
    // Entrypoint Invocation
    //==============================

    /*
     * Instantiates and invokes every entrypoint of type T declared for the
     * lifecycle stage that corresponds to entrypointType's simple name.
     *
     * Stage key derivation: PreLaunchEntrypoint -> "pre_launch"
     *
     * @param <T>            the entrypoint interface.
     * @param entrypointType the interface class.
     * @param loader         the class loader used for reflective instantiation.
     * @param invoker        a consumer that calls the appropriate lifecycle method.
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
                meta.id(), stage);
            return;
        }

        for (String className : classNames) {
            LOG.info("[PluginContainer] - Invoking - '{}' ({}) for plugin '{}'.",
                className, stage, meta.id());
            try {
                @SuppressWarnings("unchecked")
                Class<? extends T> cls =
                    (Class<? extends T>) Class.forName(className, true, loader);
                T instance = cls.getDeclaredConstructor().newInstance();
                invoker.accept(instance);
            } catch (ClassNotFoundException e) {
                throw new StrataBootException(
                    "[PluginContainer] - Fatal - Entrypoint class not found: '"
                    + className + "' (plugin: " + meta.id() + ")", e);
            } catch (Exception e) {
                throw new StrataBootException(
                    "[PluginContainer] - Fatal - Failed to invoke entrypoint '"
                    + className + "' (plugin: " + meta.id() + ")", e);
            }
        }
    }

    //==============================
    // Helpers
    //==============================

    /* Converts "PreLaunchEntrypoint" -> "pre_launch". */
    static String toStageKey(String simpleName) {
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
