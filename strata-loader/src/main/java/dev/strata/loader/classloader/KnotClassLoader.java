package dev.strata.loader.classloader;

import dev.strata.loader.StrataBootException;
import dev.strata.loader.util.StrataLogger;
import org.apache.logging.log4j.Logger;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * The <em>Knot</em> — a custom {@link URLClassLoader} that isolates engine
 * and plugin classes from the host JVM's class space.
 *
 * <p>This allows the Mixin transformer chain to intercept every class load
 * request before the JVM finalises the class definition.  The approach mirrors
 * Fabric Loader's {@code KnotClassLoader}.
 *
 * <p>The delegation model is:
 * <ol>
 *   <li>Bootstrap (JVM built-ins) — always checked first.</li>
 *   <li>Knot's own URLs (plugin JARs) — checked second.</li>
 *   <li>Parent (system / application class path) — fallback.</li>
 * </ol>
 *
 * <p><b>No game logic belongs here.</b>  This class is purely about class
 * loading mechanics.
 */
public final class KnotClassLoader extends URLClassLoader {

    private static final Logger LOG = StrataLogger.get(KnotClassLoader.class);

    static {
        // Register with ClassLoader so parallel loading is supported
        ClassLoader.registerAsParallelCapable();
    }

    public KnotClassLoader(ClassLoader parent) {
        super(new URL[0], parent);
        LOG.debug("[Knot] KnotClassLoader initialised with parent: {}", parent.getClass().getName());
    }

    /**
     * Adds a plugin JAR to this loader's URL search path.
     *
     * @param jarPath the {@link Path} to the JAR file.
     * @throws StrataBootException if the path does not exist or is not readable.
     */
    public void addJar(Path jarPath) {
        if (jarPath == null || !Files.exists(jarPath)) {
            throw new StrataBootException("Plugin JAR not found: " + jarPath);
        }
        if (!Files.isReadable(jarPath)) {
            throw new StrataBootException("Plugin JAR is not readable: " + jarPath);
        }
        try {
            URL url = jarPath.toUri().toURL();
            addURL(url);
            LOG.debug("[Knot] Added JAR to class path: {}", url);
        } catch (Exception e) {
            throw new StrataBootException("Failed to add JAR to KnotClassLoader: " + jarPath, e);
        }
    }

    /**
     * Overrides the standard load sequence to give plugin classes priority
     * over the application class path, enabling Mixin transformers to
     * intercept them before any other code sees the class bytes.
     */
    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        synchronized (getClassLoadingLock(name)) {
            // 1. Already loaded?
            Class<?> c = findLoadedClass(name);
            if (c != null) {
                if (resolve) resolveClass(c);
                return c;
            }

            // 2. Bootstrap classes (java.*, javax.*, sun.*) must always
            //    come from the bootstrap loader.
            if (isBootstrapClass(name)) {
                return super.loadClass(name, resolve);
            }

            // 3. Try to find in our own URLs (plugin JARs).
            //    The Mixin transformer chain is hooked via the MixinEngine
            //    initialised before any of these JARs are accessed.
            try {
                c = findClass(name);
                if (resolve) resolveClass(c);
                LOG.trace("[Knot] Loaded '{}' from plugin JARs.", name);
                return c;
            } catch (ClassNotFoundException ignored) {
                // Fall through to parent
            }

            // 4. Delegate to parent (system class path — API, Log4j, etc.)
            return super.loadClass(name, resolve);
        }
    }

    // -------------------------------------------------------------------------

    private static boolean isBootstrapClass(String name) {
        return name.startsWith("java.") || name.startsWith("javax.") || name.startsWith("sun.") || name.startsWith("com.sun.") || name.startsWith("jdk.");
    }
}
