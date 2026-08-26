package engine.strata.api.environment;

// ===============================================================
// Environment
// ===============================================================

/**
 * What kind of process this is: one with a renderer, or a headless server.
 *
 * <p>Fixed for the lifetime of the JVM and settled at boot, because it describes the
 * process rather than anything happening inside it. A dedicated server has no window,
 * no Vulkan device and no input; a client has all three.
 *
 * <h2>Not the same question as which world you are holding</h2>
 *
 * <p>There are two "which side am I on" questions and they have different answers.
 * This one asks whether render code may exist here at all. The other &mdash;
 * whether a particular world is the authority or a mirror of one &mdash; is asked of
 * the world itself, and in singleplayer both answers are live in the same process:
 * the environment is {@link #CLIENT} while that process holds an authoritative
 * server world <em>and</em> a mirroring client world.
 *
 * <p>Conflating them produces bugs that only appear in one configuration. Skipping
 * saves because the environment is {@code CLIENT} would stop singleplayer saving
 * anything, since the integrated server's world is authoritative despite living in a
 * client process. Skipping the renderer because a world is a mirror would be equally
 * wrong on a dedicated server, where there is no renderer to skip whatever the world
 * is.
 *
 * <h2>Where this should appear: almost nowhere</h2>
 *
 * <p>Simulation code should not ask. The package boundary is what keeps render types
 * out of it, and an environment check scattered through world logic is a sign that
 * boundary is being worked around rather than respected &mdash; the check compiles on
 * a dedicated server precisely because the class it was guarding is still on the
 * classpath, which is the thing the split exists to prevent.
 *
 * <p>The legitimate uses are few: choosing what to bootstrap at startup, and deciding
 * whether an optional client-only subsystem should be created at all.
 *
 * <p>In particular, server code should ask {@link ServerType} rather than this. How a
 * server is hosted is a property of that server, not of the process it happens to sit
 * in, and asking the process is what produces the {@code if (integrated) … else …}
 * branches that {@code ServerType} exists to prevent.
 */
public enum Environment {

    /** A process with a window, a renderer and input. May also host an integrated server. */
    CLIENT,

    /** A headless process. No window, no renderer, no input; the world and nothing else. */
    SERVER;

    private static volatile Environment current;

    // ===============================================================
    // Installation
    // ===============================================================

    /**
     * Records what kind of process this is.
     *
     * <p>Called once by the loader during boot, before any plugin entrypoint runs, so
     * that anything asking later gets a settled answer. Installing twice with
     * different values is a defect rather than a reconfiguration: code has already
     * branched on the first answer by then, and changing it would leave those
     * decisions inconsistent with each other.
     *
     * @param environment what this process is.
     * @throws IllegalStateException if a different environment was already installed.
     */
    public static void install(Environment environment) {
        if (environment == null) {
            throw new IllegalArgumentException(
                    "Cannot install a null environment");
        }
        Environment existing = current;
        if (existing != null && existing != environment) {
            throw new IllegalStateException(
                    "Already running as " + existing
                    + " and cannot become " + environment
                    + "; code has already branched on the first answer");
        }
        current = environment;
    }

    /**
     * @return what kind of process this is.
     * @throws IllegalStateException if called before the loader installed it, which
     *                               means something asked during class initialisation
     *                               rather than during boot.
     */
    public static Environment current() {
        Environment environment = current;
        if (environment == null) {
            throw new IllegalStateException(
                    "The environment was requested before the loader "
                    + "installed it. It is settled early in boot; asking sooner means asking "
                    + "from a static initialiser.");
        }
        return environment;
    }

    /** @return {@code true} if the environment has been settled. */
    public static boolean isInstalled() {
        return current != null;
    }

    // ===============================================================
    // Query
    // ===============================================================

    /** @return {@code true} if this process has a renderer. */
    public static boolean isClient() {
        return current() == CLIENT;
    }

    /** @return {@code true} if this process is headless. */
    public static boolean isServer() {
        return current() == SERVER;
    }

    /** @return {@code true} if this process can render. */
    public boolean hasRenderer() {
        return this == CLIENT;
    }

    /**
     * Discards the installed environment.
     *
     * <p>For tests, which exercise both in one JVM. Never call it from engine code:
     * anything that has already branched on the environment would be left holding a
     * decision made for a process that no longer claims to exist.
     */
    static void resetForTesting() {
        current = null;
    }
}
