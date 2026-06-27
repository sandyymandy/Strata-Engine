package dev.strata.loader.mixin;

import dev.strata.loader.StrataBootException;
import dev.strata.loader.plugin.PluginContainer;
import dev.strata.loader.util.StrataLogger;
import org.apache.logging.log4j.Logger;
import org.spongepowered.asm.launch.MixinBootstrap;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.Mixins;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Wraps the SpongePowered Mixin framework initialisation.
 *
 * <p>The Mixin system <b>must</b> be initialised before any engine or plugin
 * class is loaded by the {@link dev.strata.loader.classloader.KnotClassLoader}.
 * This class enforces that ordering — it collects configs during the scan
 * phase, then applies them in a single {@link #initialise()} call.
 *
 * <h2>Plugin contract</h2>
 * Each plugin may include a {@code [plugin_id].mixins.json} file on its
 * class path.  The Loader registers this file with Mixin, which then locates
 * target classes and queues ASM transformations.
 */
public final class MixinEngine {

    private static final Logger LOG = StrataLogger.get(MixinEngine.class);

    private final List<String> configs = new ArrayList<>();
    private boolean initialised = false;

    /**
     * Registers all Mixin configuration files declared by a plugin.
     * Must be called <em>before</em> {@link #initialise()}.
     *
     * @param plugin the plugin whose Mixin configs should be registered.
     */
    public void registerConfigs(PluginContainer plugin) {
        if (initialised) {
            throw new StrataBootException(
                    "Cannot register Mixin configs after MixinEngine has been initialised.");
        }
        List<String> pluginConfigs = plugin.meta().mixinConfigs();
        if (pluginConfigs.isEmpty()) {
            LOG.debug("[Mixin] Plugin '{}' declares no Mixin configs.", plugin.meta().id());
            return;
        }
        for (String config : pluginConfigs) {
            LOG.info("[Mixin] Queueing Mixin config '{}' from plugin '{}'.",
                    config, plugin.meta().id());
            configs.add(config);
        }
    }

    /**
     * Bootstraps SpongePowered Mixin and registers all queued configs.
     *
     * <p>After this call no further configs may be registered.
     *
     * @throws StrataBootException if Mixin fails to bootstrap.
     */
    public void initialise() {
        if (initialised) {
            throw new StrataBootException("MixinEngine.initialise() called more than once.");
        }
        LOG.info("[Mixin] Bootstrapping SpongePowered Mixin …");
        try {
            MixinBootstrap.init();
        } catch (Exception e) {
            throw new StrataBootException("Mixin bootstrap failed.", e);
        }

        for (String config : configs) {
            LOG.info("[Mixin] Registering config: {}", config);
            try {
                Mixins.addConfiguration(config);
            } catch (Exception e) {
                // Per spec: fail-fast — a bad Mixin config is fatal.
                throw new StrataBootException(
                        "Failed to register Mixin config '" + config + "'.", e);
            }
        }

        // Set the environment side (UNKNOWN = both client + server)
        MixinEnvironment.getDefaultEnvironment().setSide(MixinEnvironment.Side.UNKNOWN);

        initialised = true;
        LOG.info("[Mixin] Mixin initialisation complete. {} config(s) registered.", configs.size());
    }

    /**
     * Returns the number of Mixin configs registered.
     */
    public int configCount() {
        return configs.size();
    }

    /**
     * Returns an unmodifiable view of all registered config names.
     */
    public List<String> configs() {
        return Collections.unmodifiableList(configs);
    }
}
