package engine.strata.loader.plugin;

import engine.strata.loader.StrataBootException;
import engine.strata.loader.util.StrataLogger;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.jar.JarFile;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;

/**
 * Scans an instance {@code /plugins} directory for plugin JARs, reads each
 * JAR's {@code strata.plugin.json}, and returns a list of
 * {@link PluginContainer PluginContainers}.
 *
 * <p>Uses {@link java.nio.file.Path} and {@link java.nio.file.FileSystem}
 * abstractions throughout — {@code java.io.File} is never used directly.
 *
 * <p>The returned list is unordered. Dependency resolution and load ordering
 * is handled downstream by {@link PluginGraph}.
 */
public final class PluginScanner {

    private static final Logger LOG           = StrataLogger.get(PluginScanner.class);
    private static final String DESCRIPTOR    = "strata.plugin.json";
    private static final String JAR_EXTENSION = ".jar";

    private PluginScanner() {}

    // ===============================================================
    // Classpath (Built-in) Scanning
    // ===============================================================

    /**
     * Scans the application classpath for built-in plugin descriptors.
     *
     * <p>Every {@code strata.plugin.json} visible on the classpath is parsed into
     * a built-in {@link PluginContainer}. This is how the base plugin is
     * discovered: as a jar placed next to the loader in production, or as the
     * {@code strata-core} classes already on the classpath in developer mode.
     * Both appear identically here, so no separate dev/prod code path is needed.
     *
     * @param loader the classloader whose resources to scan.
     * @return the built-in plugins found on the classpath (possibly empty).
     * @throws StrataBootException if a descriptor is present but malformed.
     */
    public static List<PluginContainer> scanClasspath(ClassLoader loader) {
        List<PluginContainer> found = new ArrayList<>();
        try {
            java.util.Enumeration<java.net.URL> resources = loader.getResources(DESCRIPTOR);
            while (resources.hasMoreElements()) {
                java.net.URL url = resources.nextElement();
                try (Reader reader = new InputStreamReader(
                        url.openStream(), StandardCharsets.UTF_8)) {
                    PluginMeta meta = PluginMeta.parse(reader, url.toString());
                    found.add(PluginContainer.builtin(meta));
                    LOG.info("[PluginScanner] - Builtin - Discovered classpath plugin '{}' at {}",
                            meta.id(), url);
                }
            }
        } catch (IOException e) {
            throw new StrataBootException(
                    "[PluginScanner] - Fatal - Failed scanning the classpath for built-in plugins", e);
        }
        return found;
    }

    // ===============================================================
    // Scanning
    // ===============================================================

    /**
     * Scans {@code pluginsDir} for JARs and returns discovered containers.
     *
     * @param pluginsDir the directory to scan; returns an empty list if absent.
     * @return an unordered list of discovered {@link PluginContainer PluginContainers}.
     * @throws StrataBootException if a JAR is malformed, unreadable, or the path is not a directory.
     */
    public static List<PluginContainer> scan(Path pluginsDir) {
        if (!Files.exists(pluginsDir)) {
            LOG.warn("[PluginScanner] - Missing - Plugin directory '{}' does not exist. No plugins loaded.",
                pluginsDir);
            return List.of();
        }
        if (!Files.isDirectory(pluginsDir)) {
            throw new StrataBootException(
                "[PluginScanner] - Fatal - Plugin path is not a directory: "
                + pluginsDir.toAbsolutePath());
        }

        List<PluginContainer> containers = new ArrayList<>();

        try (Stream<Path> entries = Files.list(pluginsDir)) {
            entries.filter(p -> p.getFileName().toString().endsWith(JAR_EXTENSION))
                   .sorted()
                   .forEach(jar -> {
                       PluginContainer container = scanJar(jar);
                       if (container != null) {
                           containers.add(container);
                           LOG.info("[PluginScanner] - Found - Plugin '{}' v{} in '{}'.",
                               container.meta().id(),
                               container.meta().version(),
                               jar.getFileName());
                       }
                   });
        } catch (IOException e) {
            throw new StrataBootException(
                "[PluginScanner] - Fatal - Failed to list plugin directory: " + pluginsDir, e);
        }

        return containers;
    }

    // ===============================================================
    // JAR Inspection
    // ===============================================================

    private static PluginContainer scanJar(Path jarPath) {
        String jarName = jarPath.getFileName().toString();
        try (JarFile jar = new JarFile(jarPath.toFile())) {
            ZipEntry entry = jar.getEntry(DESCRIPTOR);
            if (entry == null) {
                LOG.warn("[PluginScanner] - Skipped - JAR '{}' has no '{}' descriptor.",
                    jarName, DESCRIPTOR);
                return null;
            }
            try (Reader reader = new InputStreamReader(
                    jar.getInputStream(entry), StandardCharsets.UTF_8)) {
                PluginMeta meta = PluginMeta.parse(reader, jarName + "!" + DESCRIPTOR);
                return new PluginContainer(meta, jarPath);
            }
        } catch (StrataBootException e) {
            throw e;
        } catch (IOException e) {
            throw new StrataBootException(
                "[PluginScanner] - Fatal - Failed to read JAR: " + jarName, e);
        }
    }
}
