package engine.strata.loader.classloader;

import engine.strata.loader.StrataBootException;
import engine.strata.loader.plugin.PluginContainer;
import engine.strata.loader.util.StrataLogger;
import org.apache.logging.log4j.Logger;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The <em>Knot</em> — a custom {@link URLClassLoader} that isolates engine
 * and plugin classes from the host JVM's class space.
 *
 * <p>This allows the Mixin transformer chain to intercept every class load
 * request before the JVM finalises the class definition, mirroring the
 * approach used by Fabric Loader's {@code KnotClassLoader}.
 *
 * <p>Delegation model:
 * <ol>
 *   <li>Bootstrap classes (JVM built-ins) — always checked first.</li>
 *   <li>Knot's own URLs (plugin JARs) — checked second.</li>
 *   <li>Parent (system / application classpath) — fallback.</li>
 * </ol>
 *
 * <p>No game logic belongs here. This class is purely a class loading mechanism.
 */
public final class KnotClassLoader extends URLClassLoader {

    private static final Logger LOG = StrataLogger.get(KnotClassLoader.class);

    private final List<PluginContainer> loadedPlugins = new ArrayList<>();

    static {
        ClassLoader.registerAsParallelCapable();
    }

    /**
     * @param parent the parent class loader, typically the system class loader.
     */
    public KnotClassLoader(ClassLoader parent) {
        super(new URL[0], parent);
        LOG.debug("[KnotClassLoader] - Initialised - Parent: {}", parent.getClass().getName());
    }

    // ===============================================================
    // JAR Management
    // ===============================================================

    /**
     * Adds a plugin's JAR to this loader's URL search path and records the
     * {@link PluginContainer} for retrieval during Phase 2.
     *
     * @param plugin the plugin whose JAR should be added.
     * @throws StrataBootException if the JAR does not exist or is not readable.
     */
    public void addJar(PluginContainer plugin) {
        addJar(plugin.jarPath());
        loadedPlugins.add(plugin);
    }

    /**
     * Adds a bare {@link Path} to this loader's URL search path.
     *
     * @param jarPath path to the JAR file.
     * @throws StrataBootException if the JAR does not exist or is not readable.
     */
    public void addJar(Path jarPath) {
        validateJar(jarPath);
        try {
            addURL(jarPath.toUri().toURL());
            LOG.debug("[KnotClassLoader] - AddedJar - {}", jarPath.toAbsolutePath());
        } catch (Exception e) {
            throw new StrataBootException(
                "[KnotClassLoader] - Fatal - Failed to add JAR to classpath: " + jarPath, e);
        }
    }

    /**
     * Returns an unmodifiable view of all {@link PluginContainer PluginContainers}
     * added to this loader.
     *
     * @return the ordered list of loaded plugins.
     */
    public List<PluginContainer> loadedPlugins() {
        return Collections.unmodifiableList(loadedPlugins);
    }

    // ===============================================================
    // Class Loading
    // ===============================================================

    /**
     * Overrides the standard load sequence to give plugin classes priority over
     * the application classpath, enabling Mixin transformers to intercept them
     * before any other code sees the class bytes.
     *
     * @param name    the binary name of the class.
     * @param resolve whether to resolve the class after loading.
     * @return the loaded {@link Class}.
     * @throws ClassNotFoundException if the class cannot be found anywhere in the hierarchy.
     */
    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        synchronized (getClassLoadingLock(name)) {
            Class<?> cached = findLoadedClass(name);
            if (cached != null) {
                if (resolve) resolveClass(cached);
                return cached;
            }

            // Bootstrap classes must always come from the bootstrap loader.
            if (isBootstrapClass(name)) {
                return super.loadClass(name, resolve);
            }

            // Try plugin JARs first — Mixin transformer chain intercepts here.
            try {
                Class<?> found = findClass(name);
                if (resolve) resolveClass(found);
                LOG.trace("[KnotClassLoader] - Loaded - '{}' from plugin JARs.", name);
                return found;
            } catch (ClassNotFoundException ignored) {
                // Fall through to parent.
            }

            return super.loadClass(name, resolve);
        }
    }

    // ===============================================================
    // Helpers
    // ===============================================================

    private static void validateJar(Path jarPath) {
        if (jarPath == null || !Files.exists(jarPath)) {
            throw new StrataBootException(
                "[KnotClassLoader] - Fatal - Plugin JAR not found: " + jarPath);
        }
        if (!Files.isReadable(jarPath)) {
            throw new StrataBootException(
                "[KnotClassLoader] - Fatal - Plugin JAR is not readable: " + jarPath);
        }
    }

    private static boolean isBootstrapClass(String name) {
        return name.startsWith("java.")
            || name.startsWith("javax.")
            || name.startsWith("sun.")
            || name.startsWith("com.sun.")
            || name.startsWith("jdk.");
    }
}
