package engine.strata.client.render.lod;

import engine.strata.common.world.chunk.SectionPos;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// LodRendererTest
// ===============================================================

/**
 * Verifies the render-distance root tracker: the correct spherical set of
 * top-level roots is inserted, updates are idempotent within a top-node cell, and
 * camera movement across a cell boundary reconciles the set (insert new, remove
 * gone) while keeping the node manager consistent.
 */
class LodRendererTest {

    @Test
    void radiusOneInsertsCenterPlusSixFaceNeighbours() {
        LodRenderer lod = new LodRenderer(64, 1);
        lod.updateRoots(0, 0, 0);
        // Sphere r=1 around origin: the centre plus the six axial neighbours.
        assertEquals(7, lod.rootCount());
        assertEquals(7, lod.nodeManager().topNodeCount());
        assertTrue(lod.nodeManager().hasTopNode(new SectionPos(SectionPos.MAX_LEVEL, 0, 0, 0)));
        assertTrue(lod.nodeManager().hasTopNode(
                new SectionPos(SectionPos.MAX_LEVEL, 1, 0, 0)));
    }

    @Test
    void updateIsIdempotentWithinACell() {
        LodRenderer lod = new LodRenderer(256, 2);
        lod.updateRoots(10, 20, 30);
        int first = lod.rootCount();
        // Move a little, but stay inside the same top-node cell (512 blocks wide).
        lod.updateRoots(40, 25, 33);
        assertEquals(first, lod.rootCount());
        assertEquals(first, lod.nodeManager().topNodeCount());
    }

    @Test
    void crossingACellBoundaryReconcilesRoots() {
        LodRenderer lod = new LodRenderer(256, 1);
        lod.updateRoots(0, 0, 0);
        assertTrue(lod.nodeManager().hasTopNode(new SectionPos(SectionPos.MAX_LEVEL, 0, 0, 0)));

        // Move one whole top-node span (512 blocks) along +X.
        lod.updateRoots(LodRenderer.ROOT_SPAN_BLOCKS, 0, 0);
        assertEquals(7, lod.rootCount());
        // The new centre exists; the old far-edge root (-1,0,0) has been removed.
        assertTrue(lod.nodeManager().hasTopNode(new SectionPos(SectionPos.MAX_LEVEL, 1, 0, 0)));
        assertTrue(lod.nodeManager().hasTopNode(new SectionPos(SectionPos.MAX_LEVEL, 2, 0, 0)));
        assertEquals(false, lod.nodeManager().hasTopNode(new SectionPos(SectionPos.MAX_LEVEL, -1, 0, 0)));
        // Node manager stays consistent after the churn.
        lod.nodeManager().verify();
    }

    @Test
    void forEachRootVisitsEveryRoot() {
        LodRenderer lod = new LodRenderer(256, 2);
        lod.updateRoots(0, 0, 0);
        List<Integer> ids = new ArrayList<>();
        lod.forEachRootNode(ids::add);
        assertEquals(lod.rootCount(), ids.size());
    }

    @Test
    void shrinkingRadiusRemovesFarRoots() {
        LodRenderer lod = new LodRenderer(256, 2);
        lod.updateRoots(0, 0, 0);
        int wide = lod.rootCount();

        lod.setRootRadius(1);
        lod.updateRoots(0, 0, 0);
        assertEquals(7, lod.rootCount());
        assertTrue(lod.rootCount() < wide);
        lod.nodeManager().verify();
    }
}
