//==============================
// MixinEngine
//==============================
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

/*
 * Wraps the SpongePowered Mixin framework initialisation.
 *
 * The Mixin system MUST be initialised before any engine or plugin class is
 * loaded by the KnotClassLoader. This class enforces that ordering — it
 * collects configs from all plugins during the scan phase, then applies them
 * in a single initialise() call.
 *
 * Plugin contract: each plugin may include one or more [plugin_id].mixins.json
 * files on its classpath, declared in its strata.plugin.json under "mixins".
 */
public final class MixinEngine {

    private static final Logger LOG = StrataLogger.get(MixinEngine.class);

    private final List<String> configs     = new ArrayList<>();
    private boolean            initialised = false;

    //==============================
    // Config Registration
    //==============================

    /*
     * Registers all Mixin configuration files declared by a plugin.
     * Must be called before initialise().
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

    //==============================
    // Initialisation
    //==============================

    /*
     * Bootstraps SpongePowered Mixin and registers all queued configs.
     * After this call no further configs may be registered.
     * Throws StrataBootException if Mixin fails to bootstrap or any config fails to register.
     */
    public void initialise() {
        if (initialised) {
            throw new StrataBootException(
                "[MixinEngine] - Fatal - initialise() called more than once.");
        }

        LOG.info("[MixinEngine] - Bootstrapping - Starting SpongePowered Mixin.");
        try {
            MixinBootstrap.init();
        } catch (Exception e) {
            throw new StrataBootException("[MixinEngine] - Fatal - Mixin bootstrap failed.", e);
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

    //==============================
    // Accessors
    //==============================

    public int          configCount() { return configs.size(); }
    public List<String> configs()     { return Collections.unmodifiableList(configs); }
}
