package engine.strata.loader.addon;

import engine.strata.loader.StrataBootException;
import engine.strata.loader.instance.InstanceDirectory;
import engine.strata.loader.plugin.PluginContainer;
import engine.strata.loader.util.StrataLogger;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/**
 * Detects and extracts built-in Add-ons that are embedded inside plugin JARs.
 *
 * <p>Per the spec, each plugin may contain a maximum of one embedded Add-on,
 * declared via the {@code "embedded_addon"} field in {@code strata.plugin.json}.
 * This class is invoked during Phase 2 (Load) to extract those assets into the
 * instance temp directory so the Add-on loader can mount them alongside
 * externally installed ones.
 *
 * <p>Extraction path per plugin:
 * <pre>
 * {@code <instance>/.temp/embedded/<plugin_id>/}
 * </pre>
 */
public final class EmbeddedAddonExtractor {

    private static final Logger LOG           = StrataLogger.get(EmbeddedAddonExtractor.class);
    private static final String EMBEDDED_ROOT = "embedded";

    private EmbeddedAddonExtractor() {}

    // ===============================================================
    // Extraction
    // ===============================================================

    /**
     * Iterates all loaded plugins, extracts any embedded Add-on found, and
     * returns a list of {@link Path Paths} pointing to the extracted Add-on roots.
     *
     * @param plugins  the fully loaded and ordered list of {@link PluginContainer PluginContainers}.
     * @param instance the active {@link InstanceDirectory} (used for temp path resolution).
     * @return an unmodifiable list of extracted Add-on root paths, in plugin load order.
     * @throws StrataBootException if extraction fails for any plugin.
     */
    public static List<Path> extractAll(List<PluginContainer> plugins, InstanceDirectory instance) {
        List<Path> extracted = new ArrayList<>();

        for (PluginContainer plugin : plugins) {
            String addonPath = plugin.meta().embeddedAddonPath();
            if (addonPath == null || addonPath.isBlank()) {
                LOG.debug("[EmbeddedAddonExtractor] - Skipped - Plugin '{}' has no embedded add-on.",
                    plugin.meta().id());
                continue;
            }

            Path destination = instance.temp()
                .resolve(EMBEDDED_ROOT)
                .resolve(plugin.meta().id());

            extractAddon(plugin, addonPath, destination);
            extracted.add(destination);
            LOG.info("[EmbeddedAddonExtractor] - Extracted - Plugin '{}' add-on to {}.",
                plugin.meta().id(), destination);
        }

        LOG.info("[EmbeddedAddonExtractor] - Complete - Extracted {} embedded add-on(s).",
            extracted.size());
        return List.copyOf(extracted);
    }

    // ===============================================================
    // JAR Extraction
    // ===============================================================

    private static void extractAddon(PluginContainer plugin, String addonJarPath, Path destination) {
        String prefix = addonJarPath.endsWith("/") ? addonJarPath : addonJarPath + "/";

        try (JarFile jar = new JarFile(plugin.jarPath().toFile())) {
            Enumeration<JarEntry> entries = jar.entries();
            boolean anyExtracted = false;

            while (entries.hasMoreElements()) {
                JarEntry entry    = entries.nextElement();
                String entryName  = entry.getName();

                if (!entryName.startsWith(prefix) || entryName.equals(prefix)) continue;

                String relative = entryName.substring(prefix.length());
                Path   target   = destination.resolve(relative);

                if (entry.isDirectory()) {
                    Files.createDirectories(target);
                } else {
                    Files.createDirectories(target.getParent());
                    try (InputStream in = jar.getInputStream(entry)) {
                        Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
                    }
                    anyExtracted = true;
                    LOG.trace("[EmbeddedAddonExtractor] - File - Extracted: {}", relative);
                }
            }

            if (!anyExtracted) {
                throw new StrataBootException(
                    "[EmbeddedAddonExtractor] - Fatal - Plugin '" + plugin.meta().id()
                    + "' declares embedded_addon path '" + addonJarPath
                    + "' but no files were found at that path inside the JAR.");
            }

        } catch (IOException e) {
            throw new StrataBootException(
                "[EmbeddedAddonExtractor] - Fatal - Failed to extract embedded add-on from plugin '"
                + plugin.meta().id() + "'.", e);
        }
    }
}
