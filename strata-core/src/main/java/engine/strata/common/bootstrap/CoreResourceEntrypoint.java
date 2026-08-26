package engine.strata.common.bootstrap;

import engine.strata.api.entrypoint.PreLaunchEntrypoint;
import engine.strata.common.resource.CoreResourceBootstrap;
import engine.strata.common.util.CoreLogger;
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
        MixinSelfCheck.verify();
        CoreResourceBootstrap.install();
        LOG.info("Streaming resource system installed");
    }
}
