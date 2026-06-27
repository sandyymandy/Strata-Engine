package dev.strata.loader.plugin;

import dev.strata.loader.StrataBootException;
import dev.strata.loader.util.StrataLogger;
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
import java.util.zip.ZipEntry;
import java.util.stream.Stream;

/**
 * Scans a directory for plugin JARs, reads each JAR's
 * {@code strata.plugin.json}, and returns a list of {@link PluginContainer}s.
 *
 * <p>Uses {@link java.nio.file.Path} and {@link java.nio.file.FileSystem}
 * abstractions throughout (per spec §5.2).
 */
public final class PluginScanner {

    private static final Logger LOG = StrataLogger.get(PluginScanner.class);
    private static final String DESCRIPTOR = "strata.plugin.json";
    private static final String JAR_EXTENSION = ".jar";

    private PluginScanner() {
    }

    /**
     * Scans {@code pluginsDir} for JAR files, parses each descriptor, and
     * returns an <em>unordered</em> list of containers.
     *
     * <p>Plugins are later ordered by {@link PluginGraph}.
     *
     * @param pluginsDir the directory to scan; need not exist (returns empty list if absent).
     * @return discovered plugins, may be empty.
     * @throws StrataBootException if a JAR contains no valid descriptor.
     */
    public static List<PluginContainer> scan(Path pluginsDir) {
        if (!Files.exists(pluginsDir)) {
            LOG.warn("[Scan] Plugin directory '{}' does not exist — no plugins loaded.", pluginsDir);
            return List.of();
        }
        if (!Files.isDirectory(pluginsDir)) {
            throw new StrataBootException(
                    "Plugin path is not a directory: " + pluginsDir.toAbsolutePath());
        }

        List<PluginContainer> containers = new ArrayList<>();

        try (Stream<Path> entries = Files.list(pluginsDir)) {
            entries
                    .filter(p -> p.getFileName().toString().endsWith(JAR_EXTENSION))
                    .sorted()   // deterministic scan order
                    .forEach(jar -> {
                        PluginContainer container = scanJar(jar);
                        if (container != null) {
                            containers.add(container);
                            LOG.info("[Scan] Found plugin '{}' v{} in {}",
                                    container.meta().id(),
                                    container.meta().version(),
                                    jar.getFileName());
                        }
                    });
        } catch (IOException e) {
            throw new StrataBootException(
                    "Failed to list plugin directory: " + pluginsDir, e);
        }

        return containers;
    }

    // -------------------------------------------------------------------------

    private static PluginContainer scanJar(Path jarPath) {
        String jarName = jarPath.getFileName().toString();
        try (JarFile jar = new JarFile(jarPath.toFile())) {
            ZipEntry entry = jar.getEntry(DESCRIPTOR);
            if (entry == null) {
                LOG.warn("[Scan] JAR '{}' has no '{}' — skipping.", jarName, DESCRIPTOR);
                return null;
            }
            try (Reader reader = new InputStreamReader(
                    jar.getInputStream(entry), StandardCharsets.UTF_8)) {
                PluginMeta meta = PluginMeta.parse(reader, jarName + "!" + DESCRIPTOR);
                return new PluginContainer(meta, jarPath);
            }
        } catch (StrataBootException e) {
            throw e;    // re-throw our own exceptions unchanged
        } catch (IOException e) {
            throw new StrataBootException("Failed to read JAR: " + jarName, e);
        }
    }
}
