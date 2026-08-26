package engine.strata.client.render.lod;

import engine.strata.common.world.chunk.SectionPos;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// NodeManagerTest
// ===============================================================

/**
 * Exercises the octree mutations &mdash; top-node insertion, request fulfilment,
 * expansion, collapse, and removal &mdash; and checks the structural invariants
 * through {@link NodeManager#verify()} after each, including multi-level trees.
 */
class NodeManagerTest {

    private static final SectionPos TOP = new SectionPos(SectionPos.MAX_LEVEL, 1, 2, 3);

    @Test
    void insertTopNodeIsIdempotentAndLevelChecked() {
        NodeManager m = new NodeManager(16);
        int id = m.insertTopNode(TOP);
        assertEquals(id, m.insertTopNode(TOP), "re-inserting the same top returns the same node");
        assertEquals(1, m.topNodeCount());
        assertTrue(m.hasTopNode(TOP));
        assertEquals(NodeStore.NO_NODE, m.store().parent(id));

        assertThrows(IllegalArgumentException.class,
                () -> m.insertTopNode(new SectionPos(0, 0, 0, 0)));
    }

    @Test
    void geometryFulfilsRequest() {
        NodeManager m = new NodeManager(16);
        int id = m.insertTopNode(TOP);
        assertTrue(m.isRequest(id));

        m.attachGeometry(id, 10, 0b1001_0011);
        assertFalse(m.isRequest(id));
        assertEquals(10, m.store().geometry(id));
        assertEquals(0b1001_0011, m.store().existenceMask(id));
    }

    @Test
    void expandMaterializesChildrenWithCorrectSectionsAndParents() {
        NodeManager m = new NodeManager(32);
        NodeStore s = m.store();
        int id = m.insertTopNode(TOP);
        m.attachGeometry(id, 10, 0b1001_0011); // slots 0, 1, 4, 7 exist

        int base = m.expand(id);
        assertTrue(s.isExpanded(id));
        assertEquals(4, s.childCount(id));
        assertEquals(base, m.expand(id), "expand is idempotent");

        for (int slot : new int[]{0, 1, 4, 7}) {
            int child = s.child(id, slot);
            assertEquals(TOP.child(slot), s.section(child), "child section at slot " + slot);
            assertEquals(id, s.parent(child), "child parent at slot " + slot);
            assertTrue(m.isRequest(child), "fresh child is a request until built");
        }
        assertEquals(NodeStore.NO_NODE, s.child(id, 2)); // empty slot stays absent
        m.verify();
    }

    @Test
    void multiLevelExpandThenCollapseFreesSubtree() {
        NodeManager m = new NodeManager(32);
        NodeStore s = m.store();
        int top = m.insertTopNode(TOP);
        m.attachGeometry(top, 10, 0b0000_0011); // slots 0, 1
        m.expand(top);

        int childA = s.child(top, 0);
        m.attachGeometry(childA, 20, 0b0000_0001); // slot 0
        m.expand(childA);                          // level MAX-1 -> MAX-2
        m.verify();

        int grandchild = s.child(childA, 0);
        assertEquals(TOP.child(0).child(0), s.section(grandchild));
        int liveWithTree = s.liveCount();          // top + 2 children + 1 grandchild = 4
        assertEquals(4, liveWithTree);

        m.collapse(top);
        assertFalse(s.isExpanded(top));
        assertEquals(0b0000_0011, s.existenceMask(top), "existence mask survives collapse");
        assertEquals(1, s.liveCount(), "collapse frees the whole subtree, leaving only the root");
        m.verify();
    }

    @Test
    void removeTopNodeFreesEverythingAndIdsAreReused() {
        NodeManager m = new NodeManager(32);
        NodeStore s = m.store();
        int top = m.insertTopNode(TOP);
        m.attachGeometry(top, 10, 0b0000_1111); // 4 children
        m.expand(top);
        assertEquals(5, s.liveCount());

        assertTrue(m.removeTopNode(TOP));
        assertEquals(0, m.topNodeCount());
        assertEquals(0, s.liveCount());
        assertFalse(m.hasTopNode(TOP));

        // A fresh insert reuses the freed ids from the allocator.
        int reused = m.insertTopNode(TOP);
        assertEquals(top, reused);
    }

    @Test
    void expandRejectsChildlessAndLevelZeroNodes() {
        NodeManager m = new NodeManager(32);
        int id = m.insertTopNode(TOP);
        m.attachGeometry(id, 10, 0); // no existing children
        assertThrows(IllegalStateException.class, () -> m.expand(id));

        // Walk all the way down to a level-0 node, then confirm it cannot expand.
        int node = expandDownToLevelZero(m);
        assertEquals(0, m.store().section(node).level());
        m.attachGeometry(node, 99, 0b0000_0001);
        assertThrows(IllegalStateException.class, () -> m.expand(node));
    }

    @Test
    void attachGeometryRejectsMaskChangeWhileExpanded() {
        NodeManager m = new NodeManager(16);
        int id = m.insertTopNode(TOP);
        m.attachGeometry(id, 10, 0b0000_0011);
        m.expand(id);

        assertThrows(IllegalStateException.class, () -> m.attachGeometry(id, 11, 0b0000_0111));
        m.attachGeometry(id, 12, 0b0000_0011); // same mask, new geometry: allowed
        assertEquals(12, m.store().geometry(id));
    }

    /** Expands single-child nodes from the top down until a level-0 node is reached. */
    private static int expandDownToLevelZero(NodeManager m) {
        NodeStore s = m.store();
        int node = m.insertTopNode(TOP);
        while (s.section(node).level() > 0) {
            m.attachGeometry(node, 1, 0b0000_0001); // only child slot 0 exists
            m.expand(node);
            node = s.child(node, 0);
        }
        return node;
    }
}
