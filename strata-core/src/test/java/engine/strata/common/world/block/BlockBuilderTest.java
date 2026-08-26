package engine.strata.common.world.block;

import engine.helios.physics.material.PhysicsMaterialType;
import engine.strata.api.registry.Identifier;
import engine.strata.common.util.math.AABB;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// BlockBuilderTest
// ===============================================================

/**
 * Covers {@link Block.Builder} defaults and the contradiction checks it exists
 * to enforce.
 *
 * <p>The contradiction cases are the point of the builder: the positional
 * constructors it replaced accepted every one of them silently, resolving to
 * whichever behaviour the chosen overload happened to implement.
 */
final class BlockBuilderTest {

    private static Identifier id(String path) {
        return Identifier.of(Identifier.ENGINE_NAMESPACE, path);
    }

    private static Block.Builder builder(String path) {
        return Block.builder(id(path));
    }

    // ===============================================================
    // Defaults
    // ===============================================================

    @Test
    void defaultsDescribeACollidableNonOccludingCube() {
        Block block = builder("plain").build();

        assertEquals(id("plain"), block.getId());
        assertTrue(block.isRendered());
        assertTrue(block.isCollidable());
        assertFalse(block.isFullBlock(),
                "occlusion must be opt-in; a shape that does not fill its voxel would cull "
                        + "faces that should stay visible");
        assertSame(PhysicsMaterialType.SOLID, block.getPhysicsMaterial());
        assertTrue(block.isFullCubeCollision());
        assertEquals(-1, block.getNumericId(), "numeric ids are assigned by the registry");
    }

    @Test
    void modelIdDefaultsToTheBlockIdentifier() {
        assertEquals(id("stone"), builder("stone").build().getModelId(),
                "strata:stone must resolve models/blocks/stone.json with no declaration");
    }

    @Test
    void modelIdCanBeOverriddenToShareOneModel() {
        Block block = builder("mossy_stone").model(id("stone")).build();
        assertEquals(id("stone"), block.getModelId());
    }

    @Test
    void noCollisionYieldsNoBoxes() {
        Block block = builder("flower").noCollision().build();

        assertFalse(block.isCollidable());
        assertEquals(List.of(), block.getCollisionBoxes());
        assertFalse(block.isFullCubeCollision());
    }

    @Test
    void physicsMaterialIsCarriedThrough() {
        Block block = builder("ice").fullBlock().physics(PhysicsMaterialType.ICE).build();
        assertSame(PhysicsMaterialType.ICE, block.getPhysicsMaterial());
    }

    @Test
    void explicitCollisionShapeIsStoredImmutably() {
        AABB lowerHalf = new AABB(0, 0, 0, 1, 0.5, 1);
        Block block = builder("slab_shape").collisionShape(lowerHalf).build();

        assertEquals(1, block.getCollisionBoxes().size());
        assertFalse(block.isFullCubeCollision());
        assertThrows(UnsupportedOperationException.class,
                () -> block.getCollisionBoxes().add(lowerHalf),
                "collision boxes are shared across every voxel of this type and must not be mutable");
    }

    @Test
    void collisionFromModelStartsAtTheUnitCubeUntilResolved() {
        Block block = builder("stair").collisionFromModel().build();

        assertTrue(block.isDeriveCollisionFromModel());
        assertTrue(block.isFullCubeCollision(),
                "before models resolve the block must still collide, or entities fall through it");
    }

    @Test
    void modellessBlockIsNeitherRenderedNorColliding() {
        Block block = builder("air").modelless().noCollision().build();

        assertFalse(block.isRendered());
        assertFalse(block.isCollidable());
        assertEquals(List.of(), block.getCollisionBoxes());
    }

    // ===============================================================
    // Contradictions
    // ===============================================================

    @Test
    void nullIdentifierIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> Block.builder(null));
    }

    @Test
    void nullPhysicsMaterialIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> builder("x").physics(null));
    }

    @Test
    void emptyCollisionShapeIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> builder("x").collisionShape());
    }

    @Test
    void explicitShapeAndModelDerivedShapeCannotBothBeRequested() {
        Block.Builder b = builder("conflict")
                .collisionShape(new AABB(0, 0, 0, 1, 0.5, 1))
                .collisionFromModel();

        IllegalStateException thrown = assertThrows(IllegalStateException.class, b::build);
        assertTrue(thrown.getMessage().contains("pick one"), thrown.getMessage());
    }

    @Test
    void modelDerivedCollisionRequiresCollision() {
        Block.Builder b = builder("nope").noCollision().collisionFromModel();
        assertThrows(IllegalStateException.class, b::build);
    }

    @Test
    void modelDerivedCollisionRequiresAModel() {
        Block.Builder b = builder("nope").modelless().collisionFromModel();
        assertThrows(IllegalStateException.class, b::build);
    }

    @Test
    void collisionShapeRequiresCollision() {
        Block.Builder b = builder("nope").noCollision().collisionShape(new AABB(0, 0, 0, 1, 1, 1));
        assertThrows(IllegalStateException.class, b::build);
    }

    @Test
    void modellessBlockCannotOcclude() {
        Block.Builder b = builder("nope").modelless().fullBlock();
        assertThrows(IllegalStateException.class, b::build);
    }

    @Test
    void modellessBlockCannotDeclareAModel() {
        Block.Builder b = builder("nope").modelless().model(id("stone"));
        assertThrows(IllegalStateException.class, b::build);
    }

    @Test
    void everyContradictionNamesTheOffendingBlock() {
        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> builder("guilty").noCollision().collisionFromModel().build());
        assertTrue(thrown.getMessage().contains("strata:guilty"),
                "the message must identify the block so the bad declaration is findable: "
                        + thrown.getMessage());
    }

    // ===============================================================
    // Registry identity
    // ===============================================================

    @Test
    void numericIdIsAssignableOnceOnly() {
        Block block = builder("once").build();
        block.assignNumericId((short) 7);

        assertEquals(7, block.getNumericId());
        assertThrows(IllegalStateException.class, () -> block.assignNumericId((short) 8),
                "reassigning would silently repoint every voxel already storing the old id");
    }
}
