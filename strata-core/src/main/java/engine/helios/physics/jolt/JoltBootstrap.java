package engine.helios.physics.jolt;

import com.github.stephengold.joltjni.Jolt;
import com.github.stephengold.joltjni.JoltPhysicsObject;
import electrostatic4j.snaploader.LibraryInfo;
import electrostatic4j.snaploader.LoadingCriterion;
import electrostatic4j.snaploader.NativeBinaryLoader;
import electrostatic4j.snaploader.filesystem.DirectoryPath;
import electrostatic4j.snaploader.platform.NativeDynamicLibrary;
import electrostatic4j.snaploader.platform.util.PlatformPredicate;
import engine.strata.core.util.CoreLogger;
import org.apache.logging.log4j.Logger;

// ===============================================================
// JoltBootstrap
// ===============================================================

/**
 * One-time, process-wide initialisation of the Jolt native runtime.
 *
 * <p>Jolt requires a strict global startup sequence before any physics object
 * can be constructed: extract and load the platform native library, start the
 * cleaner thread, install the default allocator and callbacks, create the type
 * factory, and register the built-in shape and constraint types. This must
 * happen exactly once per process and must not be interleaved with teardown.
 * {@link PhysicsWorld} owns per-world state and can be created and destroyed
 * many times, but it always runs on top of this single global bootstrap, so the
 * bootstrap is separated out here.
 *
 * <p>Unlike a plain LWJGL-style {@code load()}, jolt-jni ships the native as a
 * per-platform artifact that must be extracted from the classpath at runtime.
 * That extraction is delegated to JSnapLoader, which selects the correct binary
 * for the host OS and architecture. The class is fail-fast: if extraction or
 * loading fails &mdash; usually a missing or mismatched
 * {@code jolt-jni-<platform>} native jar &mdash; it throws immediately with an
 * actionable message rather than letting a later, more cryptic
 * {@code UnsatisfiedLinkError} surface deep inside body creation.
 */
public final class JoltBootstrap {

    private static final Logger LOG = CoreLogger.get(JoltBootstrap.class);

    /** The base name of the jolt-jni native library, as packaged in the jars. */
    private static final String NATIVE_LIBRARY_NAME = "joltjni";

    private static boolean initialized = false;

    private JoltBootstrap() {
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Initialisation
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Loads and initialises the Jolt native runtime if it has not been
     * initialised already. Safe to call repeatedly; only the first call does
     * any work. Synchronised so concurrent world construction cannot race the
     * global setup.
     *
     * @throws PhysicsInitException if the native library fails to load.
     */
    public static synchronized void ensureInitialized() {
        if (initialized) {
            return;
        }

        LOG.info("[JoltBootstrap] - Init - Loading Jolt native runtime");

        loadNativeLibrary();

        /*
         * Start the cleaner thread so native-backed JoltPhysicsObject instances
         * are freed automatically during JVM garbage collection. This backs the
         * close() calls elsewhere and prevents native leaks for objects that
         * escape explicit cleanup.
         */
        JoltPhysicsObject.startCleaner();

        Jolt.registerDefaultAllocator();
        Jolt.installDefaultAssertCallback();
        Jolt.installDefaultTraceCallback();

        boolean factoryCreated = Jolt.newFactory();
        if (!factoryCreated) {
            throw new PhysicsInitException(
                    "[JoltBootstrap] - Error - Jolt.newFactory() failed; the type "
                            + "factory could not be created.");
        }
        Jolt.registerTypes();

        initialized = true;
        LOG.info("[JoltBootstrap] - Init - Jolt runtime ready ({})", Jolt.versionString());
    }

    /**
     * Extracts and loads the platform-specific jolt-jni native library from the
     * classpath using JSnapLoader, which resolves the correct binary for the
     * host OS and CPU architecture.
     *
     * @throws PhysicsInitException if the native library cannot be extracted or
     *                              loaded.
     */
    private static void loadNativeLibrary() {
        LibraryInfo info = new LibraryInfo(null, NATIVE_LIBRARY_NAME, DirectoryPath.USER_DIR);
        NativeBinaryLoader loader = new NativeBinaryLoader(info);

        NativeDynamicLibrary[] libraries = {
                new NativeDynamicLibrary(
                        "linux/aarch64/com/github/stephengold", PlatformPredicate.LINUX_ARM_64),
                new NativeDynamicLibrary(
                        "linux/armhf/com/github/stephengold", PlatformPredicate.LINUX_ARM_32),
                new NativeDynamicLibrary(
                        "linux/x86-64/com/github/stephengold", PlatformPredicate.LINUX_X86_64),
                new NativeDynamicLibrary(
                        "osx/aarch64/com/github/stephengold", PlatformPredicate.MACOS_ARM_64),
                new NativeDynamicLibrary(
                        "osx/x86-64/com/github/stephengold", PlatformPredicate.MACOS_X86_64),
                new NativeDynamicLibrary(
                        "windows/x86-64/com/github/stephengold", PlatformPredicate.WIN_X86_64)
        };

        try {
            loader.registerNativeLibraries(libraries).initPlatformLibrary();
            loader.loadLibrary(LoadingCriterion.CLEAN_EXTRACTION);
        } catch (Throwable t) {
            /*
             * A Throwable here is almost always caused by the platform-specific
             * native jar being absent from the runtime classpath, or the host
             * platform being unsupported. Fail fast with guidance rather than
             * letting the error resurface later during body creation.
             */
            throw new PhysicsInitException(
                    "[JoltBootstrap] - Error - Failed to extract and load the Jolt native "
                            + "library. Ensure the correct "
                            + "'com.github.stephengold:jolt-jni-<platform>' native dependency "
                            + "is on the runtime classpath for this OS and architecture.", t);
        }
    }

    /** @return {@code true} once the global Jolt runtime has been initialised. */
    public static synchronized boolean isInitialized() {
        return initialized;
    }
}
