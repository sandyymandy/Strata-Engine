package engine.strata.core.bootstrap;

import engine.strata.api.entrypoint.InitializationEntrypoint;
import engine.strata.core.entity.Entities;
import engine.strata.core.util.CoreLogger;
import engine.strata.core.world.block.Blocks;
import org.apache.logging.log4j.Logger;

// ===============================================================
// CoreBootstrapEntrypoint
// ===============================================================

/**
 * Initialization entrypoint of the built-in base plugin: forces the engine's
 * content registries to populate before registries are frozen.
 *
 * <p>Blocks and entity types register through static initialization of their
 * registry classes. Referencing them here guarantees those classes are loaded
 * and their content registered during the initialization stage, in dependency
 * order with every other plugin, rather than lazily at first use &mdash; which
 * would risk registration after the loader freezes the registries.
 */
public final class CoreBootstrapEntrypoint implements InitializationEntrypoint {

    private static final Logger LOG = CoreLogger.get(CoreBootstrapEntrypoint.class);

    @Override
    public void onInitialize() {
        int blockCount = Blocks.count();
        // Touch the entity registry so its keys initialize during this stage.
        Entities.PLAYER.entityId();
        LOG.info("[CoreBootstrap] - Init - Registered {} built-in blocks and entity types",
                blockCount);
    }
}
