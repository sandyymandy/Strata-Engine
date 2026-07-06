package engine.strata.loader.mixin;

import engine.strata.loader.StrataBootException;
import engine.strata.loader.plugin.PluginContainer;
import engine.strata.loader.util.StrataLogger;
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
 * class is loaded by the {@link engine.strata.loader.classloader.KnotClassLoader}.
 * This class enforces that ordering — it collects configs from all plugins
 * during the scan phase, then applies them in a single {@link #initialise()} call.
 *
 * <p><b>Plugin contract:</b> each plugin may include one or more
 * {@code [plugin_id].mixins.json} files on its classpath, declared in its
 * {@code strata.plugin.json} under the {@code "mixins"} key.
 */
public final class MixinEngine {

    private static final Logger LOG = StrataLogger.get(MixinEngine.class);

    private final List<String> configs     = new ArrayList<>();
    private boolean            initialised = false;

    // ===============================================================
    // Config Registration
    // ===============================================================

    /**
     * Registers all Mixin configuration files declared by a plugin.
     * Must be called before {@link #initialise()}.
     *
     * @param plugin the plugin whose Mixin configs should be queued.
     * @throws StrataBootException if called after {@link #initialise()}.
     */
    public void registerConfigs(PluginContainer plugin) {
        if (initialised) {
            throw new StrataBootException(
                "[MixinEngine] - Fatal - Cannot register configs after initialisation.");
        }

        List<String> pluginConfigs = plugin.meta().mixinConfigs();
        if (pluginConfigs.isEmpty()) {
            LOG.debug("[MixinEngine] - Skipped - Plugin '{}' declares no Mixin configs.",
                plugin.meta().id());
            return;
        }

        for (String config : pluginConfigs) {
            LOG.info("[MixinEngine] - Queued - Config '{}' from plugin '{}'.",
                config, plugin.meta().id());
            configs.add(config);
        }
    }

    // ===============================================================
    // Initialisation
    // ===============================================================

    /**
     * Bootstraps SpongePowered Mixin and registers all queued configs, but only
     * when at least one plugin actually declares a Mixin config.
     *
     * <p>Mixin is a bytecode-transformation framework: with no configs queued
     * there is nothing to transform, so bootstrapping the transformation host is
     * skipped entirely rather than started needlessly. This is not a silent
     * failure &mdash; it is logged &mdash; and it is the correct behaviour for an
     * engine that only patches classes when a plugin asks it to.
     *
     * <p>When configs <em>are</em> present, Mixin requires a runtime host service
     * ({@link org.spongepowered.asm.service.IMixinService}). Mixin ships only the
     * Minecraft LaunchWrapper and ModLauncher services, so a standalone engine
     * must supply its own service integrated with the
     * {@link engine.strata.loader.classloader.KnotClassLoader}. Until that service
     * exists, a bootstrap failure here is fatal and reported with actionable
     * context rather than swallowed.
     *
     * @throws StrataBootException if bootstrap or config registration fails.
     */
    public void initialise() {
        if (initialised) {
            throw new StrataBootException(
                "[MixinEngine] - Fatal - initialise() called more than once.");
        }

        if (configs.isEmpty()) {
            initialised = true;
            LOG.info("[MixinEngine] - Inactive - No plugin declared a Mixin config; "
                + "skipping Mixin bootstrap (nothing to transform).");
            return;
        }

        LOG.info("[MixinEngine] - Bootstrapping - Starting SpongePowered Mixin for {} config(s).",
            configs.size());
        try {
            MixinBootstrap.init();
        } catch (Throwable t) {
            throw new StrataBootException(
                "[MixinEngine] - Fatal - Mixin bootstrap failed. Mixin 0.8.5 ships only the "
                + "Minecraft LaunchWrapper and ModLauncher host services; a standalone engine "
                + "must provide its own IMixinService integrated with the KnotClassLoader before "
                + "runtime Mixin transformation can be used. A plugin declared a Mixin config, so "
                + "this host is required. See SpongePowered/Mixin issue #46.", t);
        }

        for (String config : configs) {
            LOG.info("[MixinEngine] - Registering - Config: {}", config);
            try {
                Mixins.addConfiguration(config);
            } catch (Exception e) {
                throw new StrataBootException(
                    "[MixinEngine] - Fatal - Failed to register Mixin config '" + config + "'.", e);
            }
        }

        MixinEnvironment.getDefaultEnvironment().setSide(MixinEnvironment.Side.UNKNOWN);
        initialised = true;
        LOG.info("[MixinEngine] - Complete - Initialised with {} config(s).", configs.size());
    }

    // ===============================================================
    // Accessors
    // ===============================================================

    /** @return the number of Mixin configs registered. */
    public int configCount() { return configs.size(); }

    /** @return an unmodifiable view of all registered config names. */
    public List<String> configs() { return Collections.unmodifiableList(configs); }
}
