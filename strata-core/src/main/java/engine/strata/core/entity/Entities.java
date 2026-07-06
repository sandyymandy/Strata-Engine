package engine.strata.core.entity;

import engine.strata.api.registry.Identifier;
import engine.strata.core.entity.entities.PlayerEntity;

// ===============================================================
// Entities
// ===============================================================

/**
 * The registry of built-in entity types, exposed as {@link EntityKey} constants.
 *
 * <p>Keys are the identity and factory for each entity kind; the world spawns
 * entities through them. Kept deliberately small this pass &mdash; just the
 * player &mdash; with room to grow as the entity system expands.
 */
public final class Entities {

    private Entities() {
    }

    /** The local player entity type. */
    public static final EntityKey<PlayerEntity> PLAYER =
            EntityKey.Builder.create(PlayerEntity::new)
                    .dimensions(0.6f, 1.8f)
                    .build(Identifier.ofEngine("player"));
}
