//==============================
// KnotClassLoader
//==============================
package dev.strata.loader.classloader;

import dev.strata.loader.StrataBootException;
import dev.strata.loader.plugin.PluginContainer;
import dev.strata.loader.util.StrataLogger;
import org.apache.logging.log4j.Logger;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/*
 * The Knot — a custom URLClassLoader that isolates engine and plugin classes
 * from the host JVM's class space.
 *
 * This allows the Mixin transformer chain to intercept every class load
 * request before the JVM finalises the class definition, mirroring the
 * approach used by Fabric Loader's KnotClassLoader.
 *
 * Delegation model:
 *   1. Bootstrap (JVM built-ins)      — always checked first.
 *   2. Knot's own URLs (plugin JARs)  — checked second.
 *   3. Parent (system / app classpath) — fallback.
 *
 * No game logic belongs here. This class is purely a class loading mechanism.
 */
public final class KnotClassLoader extends URLClassLoader {

    private static final Logger LOG = StrataLogger.get(KnotClassLoader.class);

    /* Track every PluginContainer added so BootstrapEngine can retrieve them in Phase 2. */
    private final List<PluginContainer> loadedPlugins = new ArrayList<>();

    static {
        ClassLoader.registerAsParallelCapable();
    }

    public KnotClassLoader(ClassLoader parent) {
        super(new URL[0], parent);
        LOG.debug("[KnotClassLoader] - Initialised - Parent: {}", parent.getClass().getName());
    }

    //==============================
    // JAR Management
    //==============================

    /*
     * Adds a plugin JAR to this loader's URL search path and records the
     * associated PluginContainer for later retrieval.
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

    /* Overload that also records the plugin container. */
    public void addJar(PluginContainer plugin) {
        addJar(plugin.jarPath());
        loadedPlugins.add(plugin);
    }

    /* Returns an unmodifiable view of all plugin containers added to this loader. */
    public List<PluginContainer> loadedPlugins() {
        return Collections.unmodifiableList(loadedPlugins);
    }

    //==============================
    // Class Loading
    //==============================

    /*
     * Overrides the standard load sequence to give plugin classes priority
     * over the application classpath, enabling Mixin transformers to intercept
     * them before any other code sees the class bytes.
     */
    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        synchronized (getClassLoadingLock(name)) {
            Class<?> cached = findLoadedClass(name);
            if (cached != null) {
                if (resolve) resolveClass(cached);
                return cached;
            }

            /* Bootstrap classes must always come from the bootstrap loader */
            if (isBootstrapClass(name)) {
                return super.loadClass(name, resolve);
            }

            /* Try plugin JARs first (Mixin transformer chain intercepts here) */
            try {
                Class<?> found = findClass(name);
                if (resolve) resolveClass(found);
                LOG.trace("[KnotClassLoader] - Loaded - '{}' from plugin JARs.", name);
                return found;
            } catch (ClassNotFoundException ignored) {
                /* Fall through to parent */
            }

            return super.loadClass(name, resolve);
        }
    }

    //==============================
    // Helpers
    //==============================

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
