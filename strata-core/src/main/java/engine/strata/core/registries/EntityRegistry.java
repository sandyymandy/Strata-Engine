package engine.strata.core.registries;

import engine.strata.api.registry.Identifier;
import engine.strata.api.registry.Registry;
import engine.strata.core.entity.entities.PlayerEntity;
import engine.strata.core.entity.util.EntityKey;
import engine.strata.core.util.CoreLogger;
import org.apache.logging.log4j.Logger;

public class EntityRegistry {

    private static final Logger LOG = CoreLogger.get(EntityRegistry.class);

    public static final EntityKey<PlayerEntity> PLAYER = register("player",
            EntityKey.Builder.create(PlayerEntity::new).dimensions(1, 2)
    );

    private static <T extends engine.strata.core.entity.Entity> EntityKey<T> register(String id, EntityKey.Builder<T> builder) {
        Identifier identifier = Identifier.ofEngine(id);
        // Uses the concise style pattern seamlessly
        return Registry.register(Registries.ENTITY_KEY, identifier, builder.build(identifier));
    }

    public static void registerEntities() {
        LOG.info("Registering Entities");
    }
}
