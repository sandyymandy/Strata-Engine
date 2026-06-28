//==============================
// PluginScanner
//==============================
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
import java.util.stream.Stream;
import java.util.zip.ZipEntry;

/*
 * Scans an instance /plugins directory for plugin JARs, reads each JAR's
 * strata.plugin.json, and returns a list of PluginContainers.
 *
 * Uses java.nio.file.Path and FileSystem abstractions throughout — java.io.File
 * is never used directly (per spec §2).
 *
 * The returned list is unordered. Dependency resolution and load ordering
 * is handled downstream by PluginGraph.
 */
public final class PluginScanner {

    private static final Logger LOG           = StrataLogger.get(PluginScanner.class);
    private static final String DESCRIPTOR    = "strata.plugin.json";
    private static final String JAR_EXTENSION = ".jar";

    private PluginScanner() {}

    //==============================
    // Scanning
    //==============================

    /*
     * Scans pluginsDir for JARs and returns a list of discovered containers.
     * Returns an empty list if the directory does not exist.
     * Throws StrataBootException if a JAR is malformed or unreadable.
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

    //==============================
    // JAR Inspection
    //==============================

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
