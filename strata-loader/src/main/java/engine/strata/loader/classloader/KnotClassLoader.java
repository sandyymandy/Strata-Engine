package engine.strata.loader.classloader;

import engine.strata.loader.StrataBootException;
import engine.strata.loader.plugin.PluginContainer;
import engine.strata.loader.util.StrataLogger;
import org.apache.logging.log4j.Logger;
import org.spongepowered.asm.mixin.transformer.IMixinTransformer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

// ===============================================================
// KnotClassLoader
// ===============================================================

/**
 * The <em>Knot</em>: a {@link URLClassLoader} that isolates engine and plugin
 * classes and runs each plugin class through the Mixin transformer as it loads.
 *
 * <p>Class loads for plugin classes are intercepted here: the raw bytes are read
 * from the plugin jars, handed to the active {@link IMixinTransformer} (once
 * Mixin has offered it to the Strata Mixin service), and the transformed bytes
 * are defined as the class. Before the transformer is available, or for classes
 * the transformer leaves unchanged, the original bytes are defined unchanged.
 * This mirrors Fabric Loader's Knot approach and is what makes standalone Mixin
 * transformation possible outside Minecraft.
 *
 * <p>Delegation order: JVM bootstrap classes first, then this loader's own plugin
 * jars (so transformers see plugin classes before anything else), then the parent
 * classpath. The active instance is published statically so the Mixin service,
 * which Mixin constructs reflectively, can reach the loader without injection.
 *
 * <p>No game logic belongs here; this class is purely a class-loading and
 * transformation mechanism.
 */
public final class KnotClassLoader extends URLClassLoader {

    private static final Logger LOG = StrataLogger.get(KnotClassLoader.class);

    private static volatile KnotClassLoader active;

    private final List<PluginContainer> loadedPlugins = new ArrayList<>();
    private volatile IMixinTransformer mixinTransformer;

    /**
     * Best-effort sink invoked with each defined class name so the Mixin service
     * can track loaded classes. Wired after construction to avoid a hard
     * dependency on the service from the class loader.
     */
    private volatile Consumer<String> loadedClassSink;

    static {
        ClassLoader.registerAsParallelCapable();
    }

    /**
     * @param parent the parent class loader, typically the system class loader.
     */
    public KnotClassLoader(ClassLoader parent) {
        super(new URL[0], parent);
        active = this;
        LOG.debug("[KnotClassLoader] - Initialised - Parent: {}", parent.getClass().getName());
    }

    /**
     * @return the active Knot loader.
     * @throws StrataBootException if no Knot loader has been constructed yet.
     */
    public static KnotClassLoader active() {
        KnotClassLoader loader = active;
        if (loader == null) {
            throw new StrataBootException(
                "[KnotClassLoader] - Fatal - No active Knot class loader; the Mixin service was "
                + "reached before the loader was constructed.");
        }
        return loader;
    }

    // ===============================================================
    // Mixin Wiring
    // ===============================================================

    /**
     * Publishes the active Mixin transformer, after which plugin class loads are
     * transformed. Called by the Mixin service once Mixin offers its transformer.
     *
     * @param transformer the active Mixin transformer.
     */
    public void setMixinTransformer(IMixinTransformer transformer) {
        this.mixinTransformer = transformer;
        LOG.info("[KnotClassLoader] - Mixin - Transformer attached; plugin classes will be mixed.");
    }

    /**
     * Registers a sink notified with each class name as it is defined, so the
     * Mixin service can track loaded classes without the loader depending on it.
     *
     * @param sink the loaded-class consumer.
     */
    public void setLoadedClassSink(Consumer<String> sink) {
        this.loadedClassSink = sink;
    }

    // ===============================================================
    // JAR Management
    // ===============================================================

    /**
     * Adds a plugin's JAR to this loader's search path and records the container.
     *
     * @param plugin the plugin whose JAR should be added.
     * @throws StrataBootException if the JAR does not exist or is not readable.
     */
    public void addJar(PluginContainer plugin) {
        addJar(plugin.jarPath());
        loadedPlugins.add(plugin);
    }

    /**
     * Adds a bare {@link Path} to this loader's search path.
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
     * @return an unmodifiable, ordered view of all plugins added to this loader.
     */
    public List<PluginContainer> loadedPlugins() {
        return Collections.unmodifiableList(loadedPlugins);
    }

    // ===============================================================
    // Class Loading & Transformation
    // ===============================================================

    /**
     * Gives plugin classes priority over the application classpath so the Mixin
     * transformer sees them first.
     *
     * @param name    the binary name of the class.
     * @param resolve whether to resolve the class after loading.
     * @return the loaded {@link Class}.
     * @throws ClassNotFoundException if the class cannot be found in the hierarchy.
     */
    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        synchronized (getClassLoadingLock(name)) {
            Class<?> cached = findLoadedClass(name);
            if (cached != null) {
                if (resolve) {
                    resolveClass(cached);
                }
                return cached;
            }

            if (isBootstrapClass(name)) {
                return super.loadClass(name, resolve);
            }

            try {
                Class<?> found = findClass(name);
                if (resolve) {
                    resolveClass(found);
                }
                return found;
            } catch (ClassNotFoundException ignored) {
                return super.loadClass(name, resolve);
            }
        }
    }

    /**
     * Reads the class bytes from the plugin jars, runs them through the active
     * Mixin transformer if one is attached, and defines the resulting class.
     *
     * @param name the binary name of the class.
     * @return the defined {@link Class}.
     * @throws ClassNotFoundException if the class is not present in the plugin jars.
     */
    @Override
    protected Class<?> findClass(String name) throws ClassNotFoundException {
        byte[] rawBytes = getRawClassBytes(name);
        if (rawBytes == null) {
            throw new ClassNotFoundException(name);
        }

        byte[] classBytes = rawBytes;
        IMixinTransformer transformer = this.mixinTransformer;
        if (transformer != null && !isTransformerExcluded(name)) {
            try {
                byte[] transformed = transformer.transformClassBytes(name, name, rawBytes);
                if (transformed != null) {
                    classBytes = transformed;
                }
            } catch (Throwable t) {
                throw new StrataBootException(
                    "[KnotClassLoader] - Fatal - Mixin transformation failed for class '"
                    + name + "'.", t);
            }
        }

        definePackageFor(name);
        Class<?> defined = defineClass(name, classBytes, 0, classBytes.length);
        trackLoaded(name);
        LOG.trace("[KnotClassLoader] - Loaded - '{}' ({} bytes{})",
            name, classBytes.length, classBytes == rawBytes ? "" : ", transformed");
        return defined;
    }

    /**
     * Reads the raw, untransformed bytes of a class from this loader's plugin
     * jars, as a resource lookup on the binary class name.
     *
     * @param name the binary class name.
     * @return the class bytes, or {@code null} if not found in the plugin jars.
     */
    public byte[] getRawClassBytes(String name) {
        String resource = name.replace('.', '/') + ".class";
        URL url = findResource(resource);
        if (url == null) {
            return null;
        }
        try (InputStream in = url.openStream()) {
            return readAll(in);
        } catch (IOException e) {
            throw new StrataBootException(
                "[KnotClassLoader] - Fatal - Failed reading class bytes for '" + name + "'.", e);
        }
    }

    private void definePackageFor(String className) {
        int lastDot = className.lastIndexOf('.');
        if (lastDot < 0) {
            return;
        }
        String packageName = className.substring(0, lastDot);
        if (getDefinedPackage(packageName) == null) {
            try {
                definePackage(packageName, null, null, null, null, null, null, null);
            } catch (IllegalArgumentException alreadyDefined) {
                /* Defined concurrently by another thread; safe to ignore. */
            }
        }
    }

    private void trackLoaded(String name) {
        Consumer<String> sink = this.loadedClassSink;
        if (sink == null) {
            return;
        }
        try {
            sink.accept(name);
        } catch (Throwable ignored) {
            /* Class tracking is best-effort and must never break class loading. */
        }
    }

    private boolean isTransformerExcluded(String name) {
        /*
         * The Mixin framework, its service, and the loader itself must never be
         * transformed; they are loaded from the parent, not the plugin jars, but
         * this guard keeps the boundary explicit.
         */
        return name.startsWith("org.spongepowered.asm.")
            || name.startsWith("engine.strata.loader.");
    }

    // ===============================================================
    // Helpers
    // ===============================================================

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(4096);
        byte[] buffer = new byte[4096];
        int read;
        while ((read = in.read(buffer)) != -1) {
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }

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
