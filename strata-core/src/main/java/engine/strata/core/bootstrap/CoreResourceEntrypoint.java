package engine.strata.core.bootstrap;

import engine.strata.api.entrypoint.PreLaunchEntrypoint;
import engine.strata.core.resource.CoreResourceBootstrap;
import engine.strata.core.util.CoreLogger;
import org.apache.logging.log4j.Logger;

// ===============================================================
// CoreResourceEntrypoint
// ===============================================================

/**
 * Pre-launch entrypoint of the built-in base plugin: publishes the core's
 * streaming resource system into the API resource provider.
 *
 * <p>Installing at pre-launch means the resource manager and addon-pack factory
 * exist before the loader's Phase 2 mounts addon sources into them, and before
 * any later entrypoint resolves assets. The core never calls the loader; it only
 * makes its resource system available through the API surface the loader reads.
 */
public final class CoreResourceEntrypoint implements PreLaunchEntrypoint {

    private static final Logger LOG = CoreLogger.get(CoreResourceEntrypoint.class);

    @Override
    public void onPreLaunch() {
        CoreResourceBootstrap.install();
        LOG.info("[CoreBootstrap] - PreLaunch - Streaming resource system installed");
    }
}
