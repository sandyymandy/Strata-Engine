package engine.strata.loader.mixin;

import engine.strata.api.environment.Environment;
import engine.strata.loader.StrataBootException;
import engine.strata.loader.plugin.PluginContainer;
import engine.strata.loader.util.StrataLogger;
import org.apache.logging.log4j.Logger;
import org.spongepowered.asm.launch.MixinBootstrap;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.Mixins;

import java.lang.reflect.Method;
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
                "Cannot register configs after initialisation.");
        }

        List<String> pluginConfigs = plugin.meta().mixinConfigs();
        if (pluginConfigs.isEmpty()) {
            LOG.debug("Skipped plugin '{}' declares no Mixin configs.",
                plugin.meta().id());
            return;
        }

        for (String config : pluginConfigs) {
            LOG.info("Queued config '{}' from plugin '{}'.",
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
     * <p>The {@link engine.strata.loader.classloader.KnotClassLoader} must already
     * exist and hold the plugin jars when this runs: Mixin offers its transformer
     * during the bootstrap, the service answers that offer by publishing the
     * transformer to the live loader, and the config files themselves are read back
     * out of the plugin jars.
     *
     * @throws StrataBootException if bootstrap or config registration fails.
     */
    public void initialise() {
        if (initialised) {
            throw new StrataBootException(
                "initialise() called more than once.");
        }

        if (configs.isEmpty()) {
            initialised = true;
            LOG.info("No plugin declared a Mixin config; "
                + "skipping Mixin bootstrap (nothing to transform).");
            return;
        }

        LOG.info("Starting SpongePowered Mixin for {} config(s).",
            configs.size());
        try {
            MixinBootstrap.init();
        } catch (Throwable t) {
            throw new StrataBootException(
                "Mixin bootstrap failed. The engine hosts Mixin itself through "
                + "StrataMixinService, registered in META-INF/services and backed by the "
                + "KnotClassLoader, so this is a fault in that host rather than a missing "
                + "one: check that the Knot loader exists and holds the plugin jars before "
                + "this call.", t);
        }

        /*
         * Before the configs, not after: a config's sided mixins are selected as it is
         * parsed, so a side arriving later would be too late for them.
         */
        MixinEnvironment.getDefaultEnvironment().setSide(currentSide());

        for (String config : configs) {
            LOG.info("Config: {}", config);
            try {
                Mixins.addConfiguration(config);
            } catch (Exception e) {
                throw new StrataBootException(
                    "Failed to register Mixin config '" + config + "'.", e);
            }
        }

        advanceToDefaultPhase();
        initialised = true;
        LOG.info("Initialised with {} config(s) on side {}.",
            configs.size(), MixinEnvironment.getDefaultEnvironment().getSide());
    }

    /**
     * Mixin selects no config below the {@code DEFAULT} phase, and nothing public moves
     * the phase: {@code MixinBootstrap.getPlatform().inject()} and
     * {@code MixinEnvironment.init(Phase)} both leave it at {@code PREINIT}, and
     * {@code gotoPhase} is package-private in every Mixin build, the Fabric fork
     * included. Reflection is therefore the only route, and it fails loudly rather than
     * leaving mixins silently inert &mdash; which is the fault this whole path was
     * fixed for.
     */
    private static void advanceToDefaultPhase() {
        gotoPhase(MixinEnvironment.Phase.INIT);
        gotoPhase(MixinEnvironment.Phase.DEFAULT);
    }

    private static void gotoPhase(MixinEnvironment.Phase phase) {
        try {
            Method gotoPhase = MixinEnvironment.class
                .getDeclaredMethod("gotoPhase", MixinEnvironment.Phase.class);
            gotoPhase.setAccessible(true);
            gotoPhase.invoke(null, phase);
        } catch (ReflectiveOperationException e) {
            throw new StrataBootException(
                "Could not advance the Mixin phase to " + phase
                + ". MixinEnvironment.gotoPhase(Phase) is package-private and reached by "
                + "reflection because no public API moves the phase; if it has moved or "
                + "changed shape, no config will ever be selected and every mixin will "
                + "silently do nothing. See AI info/StrataEngine_Mixin_Plan.md.", e);
        }
    }

    /**
     * The side sided mixins are selected against. Left {@code UNKNOWN} only when the
     * environment has not been installed, which outside a test means Mixin is being
     * initialised before the boot settled it.
     */
    private static MixinEnvironment.Side currentSide() {
        if (!Environment.isInstalled()) {
            return MixinEnvironment.Side.UNKNOWN;
        }
        return Environment.current() == Environment.SERVER
            ? MixinEnvironment.Side.SERVER
            : MixinEnvironment.Side.CLIENT;
    }

    // ===============================================================
    // Accessors
    // ===============================================================

    /** @return the number of Mixin configs registered. */
    public int configCount() { return configs.size(); }

    /** @return an unmodifiable view of all registered config names. */
    public List<String> configs() { return Collections.unmodifiableList(configs); }
}
