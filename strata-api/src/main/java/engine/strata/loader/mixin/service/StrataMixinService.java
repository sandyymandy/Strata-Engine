package engine.strata.loader.mixin.service;

import engine.strata.loader.classloader.KnotClassLoader;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.launch.platform.container.ContainerHandleVirtual;
import org.spongepowered.asm.launch.platform.container.IContainerHandle;
import org.spongepowered.asm.logging.ILogger;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.transformer.IMixinTransformer;
import org.spongepowered.asm.mixin.transformer.IMixinTransformerFactory;
import org.spongepowered.asm.service.IClassBytecodeProvider;
import org.spongepowered.asm.service.IClassProvider;
import org.spongepowered.asm.service.IClassTracker;
import org.spongepowered.asm.service.IMixinAuditTrail;
import org.spongepowered.asm.service.IMixinInternal;
import org.spongepowered.asm.service.ITransformer;
import org.spongepowered.asm.service.ITransformerProvider;
import org.spongepowered.asm.service.MixinServiceAbstract;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

// ===============================================================
// StrataMixinService
// ===============================================================

/**
 * The engine's Mixin service: the standalone, {@link KnotClassLoader}-integrated
 * {@link org.spongepowered.asm.service.IMixinService} that lets Mixin apply
 * transformations at runtime outside Minecraft.
 *
 * <p>Mixin 0.8.5 ships only Minecraft host services (LaunchWrapper, ModLauncher),
 * so a standalone engine must provide its own, exactly as Fabric does with its
 * Knot service. This class extends {@link MixinServiceAbstract} and supplies the
 * providers Mixin needs, all backed by the active {@link KnotClassLoader}:
 * <ul>
 *   <li>the <b>class provider</b> resolves and loads classes through Knot;</li>
 *   <li>the <b>bytecode provider</b> reads raw class bytes from Knot and parses
 *       them into ASM {@link ClassNode}s for Mixin to inspect;</li>
 *   <li>the <b>class tracker</b> records which classes have loaded and which are
 *       invalid, so Mixin never tries to transform a class already defined;</li>
 *   <li>the <b>transformer provider</b> is empty &mdash; the engine uses no
 *       legacy transformers.</li>
 * </ul>
 *
 * <p>Mixin hands the service its transformer factory through {@link #offer};
 * the service builds the transformer, registers it with the environment, and
 * publishes it to the Knot loader so every plugin class is transformed as it
 * loads. The service is instantiated reflectively by Mixin, so it discovers the
 * live Knot loader through {@link KnotClassLoader#active()} rather than by
 * injection.
 */
public final class StrataMixinService extends MixinServiceAbstract
        implements IClassProvider, IClassBytecodeProvider, IClassTracker, ITransformerProvider {

    private final Set<String> loadedClasses = ConcurrentHashMap.newKeySet();
    private final Set<String> invalidClasses = ConcurrentHashMap.newKeySet();

    private volatile IMixinTransformer transformer;

    // ===============================================================
    // Service Identity
    // ===============================================================

    @Override
    public String getName() {
        return "Strata";
    }

    @Override
    public boolean isValid() {
        return true;
    }

    /**
     * The phase Mixin starts in. It must be {@code PREINIT}: reporting {@code DEFAULT}
     * claims pre-init has already passed, which is what produced "Initialising mixin
     * subsystem after game pre-init phase". {@link engine.strata.loader.mixin.MixinEngine}
     * advances the phase once the configs are registered.
     */
    @Override
    public MixinEnvironment.Phase getInitialPhase() {
        return MixinEnvironment.Phase.PREINIT;
    }

    /*
     * Compatibility levels are intentionally not overridden. MixinServiceAbstract
     * returns null for both the minimum and maximum, meaning the service imposes
     * no ceiling and Mixin uses its own supported range. The CompatibilityLevel
     * enum in Mixin 0.8.5 tops out well below the JDK this engine runs on, so
     * naming a specific level here would either fail to compile or wrongly cap
     * the level; leaving it to the base keeps the service version-proof.
     */

    // ===============================================================
    // Transformer Wiring
    // ===============================================================

    /**
     * Receives Mixin internals offered during initialisation. When the
     * transformer factory is offered, the service builds the transformer,
     * registers it as the environment's active transformer, and publishes it to
     * the Knot loader so class loads are intercepted and mixed.
     *
     * @param internal an internal component offered by Mixin.
     */
    @Override
    public void offer(IMixinInternal internal) {
        if (internal instanceof IMixinTransformerFactory factory) {
            this.transformer = factory.createTransformer();
            MixinEnvironment.getDefaultEnvironment().setActiveTransformer(this.transformer);
            KnotClassLoader knot = KnotClassLoader.active();
            knot.setMixinTransformer(this.transformer);
            knot.setLoadedClassSink(this::registerLoadedClass);
        }
        super.offer(internal);
    }

    // ===============================================================
    // Provider Wiring
    // ===============================================================

    @Override
    public IClassProvider getClassProvider() {
        return this;
    }

    @Override
    public IClassBytecodeProvider getBytecodeProvider() {
        return this;
    }

    @Override
    public ITransformerProvider getTransformerProvider() {
        return this;
    }

    @Override
    public IClassTracker getClassTracker() {
        return this;
    }

    @Override
    public IMixinAuditTrail getAuditTrail() {
        return null;
    }

    // ===============================================================
    // Platform & Containers
    // ===============================================================

    @Override
    public Collection<String> getPlatformAgents() {
        return List.of("org.spongepowered.asm.launch.platform.MixinPlatformAgentDefault");
    }

    @Override
    public IContainerHandle getPrimaryContainer() {
        return new ContainerHandleVirtual(getName());
    }

    @Override
    public InputStream getResourceAsStream(String name) {
        return KnotClassLoader.active().getResourceAsStream(name);
    }

    // ===============================================================
    // IClassProvider
    // ===============================================================

    @Override
    public URL[] getClassPath() {
        return new URL[0];
    }

    @Override
    public Class<?> findClass(String name) throws ClassNotFoundException {
        return KnotClassLoader.active().loadClass(name);
    }

    @Override
    public Class<?> findClass(String name, boolean initialize) throws ClassNotFoundException {
        return Class.forName(name, initialize, KnotClassLoader.active());
    }

    @Override
    public Class<?> findAgentClass(String name, boolean initialize) throws ClassNotFoundException {
        return Class.forName(name, initialize, KnotClassLoader.active().getParent());
    }

    // ===============================================================
    // IClassBytecodeProvider
    // ===============================================================

    @Override
    public ClassNode getClassNode(String name) throws ClassNotFoundException, IOException {
        return getClassNode(name, true);
    }

    /**
     * Mixin asks for classes that are not in the plugin jars: while building an injector
     * it reads its own framework types, {@code CallbackInfoReturnable} first, and those
     * live on the parent classpath. Reading only the plugin jars therefore failed to
     * resolve every injector, so a miss falls back to the loader's full resource search.
     */
    @Override
    public ClassNode getClassNode(String name, boolean runTransformers)
            throws ClassNotFoundException, IOException {
        KnotClassLoader knot = KnotClassLoader.active();
        byte[] bytes = knot.getRawClassBytes(name);
        if (bytes == null) {
            bytes = readParentClass(knot, name);
        }
        if (bytes == null) {
            throw new ClassNotFoundException(name);
        }
        ClassNode node = new ClassNode();
        new ClassReader(knot.widen(name, bytes)).accept(node, 0);
        return node;
    }

    private static byte[] readParentClass(KnotClassLoader knot, String name)
            throws IOException {
        String resource = name.replace('.', '/') + ".class";
        try (InputStream in = knot.getResourceAsStream(resource)) {
            return in == null ? null : in.readAllBytes();
        }
    }

    // ===============================================================
    // IClassTracker
    // ===============================================================

    @Override
    public void registerInvalidClass(String className) {
        invalidClasses.add(className);
    }

    @Override
    public boolean isClassLoaded(String className) {
        return loadedClasses.contains(className);
    }

    @Override
    public String getClassRestrictions(String className) {
        return "";
    }

    /**
     * Records that a class has been loaded, called by the Knot loader as it
     * defines each class so Mixin never attempts to transform an already-defined
     * class.
     *
     * @param className the binary name of the loaded class.
     */
    public void registerLoadedClass(String className) {
        loadedClasses.add(className);
    }

    // ===============================================================
    // ITransformerProvider
    // ===============================================================

    @Override
    public Collection<ITransformer> getTransformers() {
        return Collections.emptyList();
    }

    @Override
    public Collection<ITransformer> getDelegatedTransformers() {
        return Collections.emptyList();
    }

    @Override
    public void addTransformerExclusion(String name) {
        // No legacy transformer chain, so exclusions are not tracked.
    }

    // ===============================================================
    // Logging
    // ===============================================================

    @Override
    protected ILogger createLogger(String name) {
        return new StrataMixinLogger(name);
    }
}
