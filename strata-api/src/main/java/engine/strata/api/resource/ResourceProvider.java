package engine.strata.api.resource;

// ===============================================================
// ResourceProvider
// ===============================================================

/**
 * Service holder that exposes Core's concrete resource system to the Loader
 * without a compile-time dependency on {@code strata-core}.
 *
 * <p>The architecture loads {@code strata-core} as a distinct runtime module
 * after verification, so the Loader cannot reference Core's concrete
 * {@link ResourceManager} or {@link AddonPackFactory} classes directly. Instead,
 * Core installs its implementations here during its own initialization, and the
 * Loader retrieves them through this API-level holder.
 *
 * <p>This keeps the heavyweight, robust streaming resource system in Core (where
 * the rendering and asset systems that need it live) while the Loader retains
 * only the lightweight bootstrap reader it needs to open {@code game.zip} and
 * provision an instance. The dependency arrow stays pointed the correct way:
 * the Loader depends only on {@code strata-api}.
 *
 * <p>Access is fail-fast: requesting a service before Core has installed it
 * throws, rather than returning {@code null} and deferring the failure.
 */
public final class ResourceProvider {

    private static volatile ResourceManager resourceManager;
    private static volatile AddonPackFactory addonPackFactory;

    private ResourceProvider() {
    }

    // ===============================================================
    // Installation (called by Core)
    // ===============================================================

    /**
     * Installs Core's concrete resource system. Called once by {@code strata-core}
     * during its initialization, before the Loader mounts any addon packs.
     *
     * @param manager the shared {@link ResourceManager} implementation.
     * @param factory the {@link AddonPackFactory} for building packs from sources.
     * @throws IllegalArgumentException if either argument is {@code null}.
     */
    public static void install(ResourceManager manager, AddonPackFactory factory) {
        if (manager == null || factory == null) {
            throw new IllegalArgumentException(
                    "ResourceProvider.install requires a non-null manager and factory");
        }
        resourceManager = manager;
        addonPackFactory = factory;
    }

    // ===============================================================
    // Retrieval (called by Loader)
    // ===============================================================

    /**
     * @return {@code true} if Core has installed its resource system.
     */
    public static boolean isInstalled() {
        return resourceManager != null && addonPackFactory != null;
    }

    /**
     * Returns the shared {@link ResourceManager} installed by Core.
     *
     * @return the resource manager.
     * @throws IllegalStateException if Core has not installed its resource system yet.
     */
    public static ResourceManager resourceManager() {
        ResourceManager manager = resourceManager;
        if (manager == null) {
            throw new IllegalStateException(
                    "ResourceProvider - Error - ResourceManager requested before strata-core "
                            + "installed its resource system; ensure Core initializes before Phase 2 Load");
        }
        return manager;
    }

    /**
     * Returns the {@link AddonPackFactory} installed by Core.
     *
     * @return the addon pack factory.
     * @throws IllegalStateException if Core has not installed its resource system yet.
     */
    public static AddonPackFactory addonPackFactory() {
        AddonPackFactory factory = addonPackFactory;
        if (factory == null) {
            throw new IllegalStateException(
                    "ResourceProvider - Error - AddonPackFactory requested before strata-core "
                            + "installed its resource system; ensure Core initializes before Phase 2 Load");
        }
        return factory;
    }
}
