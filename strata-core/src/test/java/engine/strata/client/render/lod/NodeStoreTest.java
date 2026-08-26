package engine.strata.client.render.lod;

import engine.strata.common.world.chunk.SectionPos;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// NodeStoreTest
// ===============================================================

/**
 * Verifies node storage: field round-trips, compacted child-slot indexing through
 * the existence mask, run allocation/reuse, backing-array growth, the packed GPU
 * mirror layout, and dirty-set tracking.
 */
class NodeStoreTest {

    @Test
    void fieldsRoundTrip() {
        NodeStore store = new NodeStore(8);
        int id = store.allocate();
        SectionPos pos = new SectionPos(3, -7, 2, 9);

        store.setSection(id, pos);
        store.setGeometry(id, 55);
        store.setParent(id, 4);

        assertEquals(pos, store.section(id));
        assertEquals(55, store.geometry(id));
        assertTrue(store.hasGeometry(id));
        assertEquals(4, store.parent(id));
        assertEquals(1, store.liveCount());
    }

    @Test
    void childSlotsResolveThroughCompactedMask() {
        NodeStore store = new NodeStore(64);
        int parent = store.allocate();
        // Slots 1, 3, 5 exist -> a run of three compacted children.
        int mask = (1 << 1) | (1 << 3) | (1 << 5);
        store.setExistenceMask(parent, mask);
        assertEquals(3, store.childCount(parent));

        // Before expansion, every slot resolves to NO_NODE (children not materialized).
        assertFalse(store.isExpanded(parent));
        assertEquals(NodeStore.NO_NODE, store.child(parent, 1));

        int run = store.allocateRun(store.childCount(parent));
        store.expand(parent, run);

        assertTrue(store.isExpanded(parent));
        assertEquals(NodeStore.NO_NODE, store.child(parent, 0));
        assertEquals(run, store.child(parent, 1));       // compact index 0
        assertEquals(NodeStore.NO_NODE, store.child(parent, 2));
        assertEquals(run + 1, store.child(parent, 3));   // compact index 1
        assertEquals(run + 2, store.child(parent, 5));   // compact index 2
        assertEquals(NodeStore.NO_NODE, store.child(parent, 6));

        store.collapse(parent);
        assertFalse(store.isExpanded(parent));
        assertEquals(NodeStore.NO_NODE, store.child(parent, 1));
        assertEquals(mask, store.existenceMask(parent)); // mask survives collapse
    }

    @Test
    void freedRunsAreReusedBySameSize() {
        NodeStore store = new NodeStore(16);
        int first = store.allocateRun(3);
        store.freeRun(first, 3);
        int reused = store.allocateRun(3);
        assertEquals(first, reused, "a freed size-3 run should be reused by the next size-3 request");

        // A size-2 request cannot reuse the size-3 bucket, so it bump-allocates.
        int two = store.allocateRun(2);
        assertEquals(store.highWater() - 2, two);
    }

    @Test
    void growsBackingStorageBeyondInitialCapacity() {
        NodeStore store = new NodeStore(2);
        int[] ids = new int[10];
        for (int i = 0; i < ids.length; i++) {
            ids[i] = store.allocate();
            store.setGeometry(ids[i], i); // packs into the (grown) mirror without throwing
        }
        assertEquals(10, store.liveCount());
        for (int i = 0; i < ids.length; i++) {
            assertTrue(store.isLive(ids[i]));
            assertEquals(i, store.geometry(ids[i]));
        }
    }

    @Test
    void gpuMirrorMatchesPackedLayout() {
        NodeStore store = new NodeStore(8);
        int id = store.allocate();
        SectionPos pos = new SectionPos(2, -3, 5, 7);
        int childRun = 100;
        int mask = 0b1011_0101;

        store.setSection(id, pos);
        store.setGeometry(id, 42);
        store.setExistenceMask(id, mask);
        store.expand(id, childRun);

        ByteBuffer m = store.gpuMirror();
        int base = id * NodeStore.GPU_STRIDE;
        long lo = m.getInt(base) & 0xFFFF_FFFFL;
        long hi = m.getInt(base + 4) & 0xFFFF_FFFFL;
        assertEquals(pos.toLong(), (hi << 32) | lo);
        assertEquals(42, m.getInt(base + 8));

        int packed = m.getInt(base + 12);
        assertEquals(childRun, packed & 0x007F_FFFF);          // low 23 bits: pointer
        assertEquals(1, (packed >>> 23) & 0x1);                // bit 23: expanded flag
        assertEquals(mask & 0xFF, (packed >>> 24) & 0xFF);     // top 8 bits: existence mask

        // An unexpanded node with an existence mask packs pointer 0 and flag 0.
        int leaf = store.allocate();
        store.setExistenceMask(leaf, mask);
        int leafPacked = m.getInt(leaf * NodeStore.GPU_STRIDE + 12);
        assertEquals(0, leafPacked & 0x007F_FFFF);
        assertEquals(0, (leafPacked >>> 23) & 0x1);
        assertEquals(mask & 0xFF, (leafPacked >>> 24) & 0xFF);
    }

    @Test
    void dirtyTracksChangesAndClears() {
        NodeStore store = new NodeStore(4);
        int a = store.allocate();
        store.clearDirty();
        assertEquals(0, store.dirtyCount());

        store.setGeometry(a, 5);
        int b = store.allocate();
        assertEquals(2, store.dirtyCount());

        List<Integer> visited = new ArrayList<>();
        store.forEachDirty(visited::add);
        assertEquals(List.of(a, b), visited);

        // Freeing a dirty node drops it from the pending set.
        store.freeRun(a, 1);
        assertEquals(1, store.dirtyCount());
        assertFalse(store.isLive(a));
    }

    @Test
    void rejectsBadArgumentsAndDeadNodes() {
        NodeStore store = new NodeStore(4);
        assertThrows(IllegalArgumentException.class, () -> store.allocateRun(0));
        assertThrows(IllegalArgumentException.class, () -> store.allocateRun(9));
        int id = store.allocate();
        store.freeRun(id, 1);
        assertThrows(IllegalArgumentException.class, () -> store.geometry(id));
    }
}
