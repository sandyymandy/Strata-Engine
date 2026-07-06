package engine.strata.core.entity;

import engine.strata.api.registry.Identifier;
import engine.strata.core.world.World;

// ===============================================================
// EntityKey
// ===============================================================

/**
 * A typed descriptor for an entity kind: how to construct it plus its identity
 * and collision dimensions.
 *
 * <p>Adapted from the original engine's {@code EntityKey}, trimmed to the fields
 * this pass needs. The heavier model-capability flags (gender, NSFW bones) from
 * the original belong to the animation/model system, which is deferred, so they
 * are intentionally not carried here yet. A key both creates its entities and
 * serves as their registry identity.
 *
 * @param <T> the entity type this key produces.
 */
public final class EntityKey<T extends Entity> {

    /**
     * Constructs an entity of type {@code T} bound to a world.
     *
     * @param <T> the entity type.
     */
    @FunctionalInterface
    public interface EntityFactory<T extends Entity> {
        T create(EntityKey<T> key, World world);
    }

    private final EntityFactory<T> factory;
    private final Identifier entityId;
    private final float width;
    private final float height;

    // ===============================================================
    // Construction
    // ===============================================================

    private EntityKey(EntityFactory<T> factory, Identifier entityId, float width, float height) {
        this.factory = factory;
        this.entityId = entityId;
        this.width = width;
        this.height = height;
    }

    /**
     * Creates an instance of this entity type in the given world.
     *
     * @param world the world the entity belongs to.
     * @return the new entity.
     */
    public T create(World world) {
        return factory.create(this, world);
    }

    // ===============================================================
    // Access
    // ===============================================================

    public Identifier entityId() {
        return entityId;
    }

    public float width() {
        return width;
    }

    public float height() {
        return height;
    }

    // ===============================================================
    // Builder
    // ===============================================================

    /**
     * Fluent builder for an {@link EntityKey}. Dimensions default to a
     * human-sized box until overridden.
     *
     * @param <T> the entity type.
     */
    public static final class Builder<T extends Entity> {

        private final EntityFactory<T> factory;
        private float width = 0.6f;
        private float height = 1.8f;

        private Builder(EntityFactory<T> factory) {
            this.factory = factory;
        }

        public static <T extends Entity> Builder<T> create(EntityFactory<T> factory) {
            return new Builder<>(factory);
        }

        public Builder<T> dimensions(float width, float height) {
            this.width = width;
            this.height = height;
            return this;
        }

        public EntityKey<T> build(Identifier entityId) {
            return new EntityKey<>(factory, entityId, width, height);
        }
    }
}
