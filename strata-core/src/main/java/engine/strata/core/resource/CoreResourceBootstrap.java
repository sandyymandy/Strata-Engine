package engine.strata.core.resource;

import engine.strata.api.resource.ResourceProvider;
import engine.strata.core.util.CoreLogger;
import org.apache.logging.log4j.Logger;

// ===============================================================
// CoreResourceBootstrap
// ===============================================================

/**
 * Installs Core's resource system into the API-level
 * {@link ResourceProvider} so the Loader can use it without a compile-time
 * dependency on {@code strata-core}.
 *
 * <p>The architecture loads Core as a distinct runtime module after
 * verification. As part of Core coming online, this bootstrap publishes the
 * shared {@link EngineResourceManager} and an {@link EngineAddonPackFactory}
 * into {@code ResourceProvider}. From that point the Loader &mdash; which holds
 * only a lightweight bootstrap reader &mdash; retrieves the robust streaming
 * manager and pack factory through the API and mounts discovered addon sources
 * into them.
 *
 * <p>Idempotent: repeated installation simply re-publishes the same shared
 * instances.
 */
public final class CoreResourceBootstrap {

    private static final Logger LOG = CoreLogger.get(CoreResourceBootstrap.class);

    private CoreResourceBootstrap() {
    }

    /**
     * Publishes Core's resource manager and addon-pack factory into the shared
     * {@link ResourceProvider}.
     */
    public static void install() {
        ResourceProvider.install(
                EngineResourceManager.instance(),
                new EngineAddonPackFactory());
        LOG.info("[CoreResource] - Installed - Resource manager and addon pack factory "
                + "published to the API ResourceProvider.");
    }
}
