package engine.strata.client.render.lod;

import engine.strata.common.world.chunk.SectionPos;

import java.util.HashMap;
import java.util.Map;

// ===============================================================
// NodeManager
// ===============================================================

/**
 * Owns the sparse LOD octree: the tree of {@link NodeStore} nodes the GPU
 * traversal walks to decide what to draw and at what detail. It maintains the
 * structural invariants while the render-distance tracker inserts and removes
 * roots and asynchronous mesh builds land out of order.
 *
 * <p>The node types follow the design:
 * <ul>
 *   <li><strong>Top nodes</strong> are the coarsest sections (level
 *       {@link SectionPos#MAX_LEVEL}) around the camera and have no parent; they
 *       are the roots the traversal descends from.</li>
 *   <li><strong>Leaf nodes</strong> carry geometry but are not expanded &mdash;
 *       the current bottom of detail in their direction.</li>
 *   <li><strong>Inner nodes</strong> are expanded: their existing children are
 *       materialized into a compacted run.</li>
 *   <li><strong>Requests</strong> are nodes that do not yet carry geometry &mdash;
 *       placeholders awaiting an asynchronous build ({@link #isRequest(int)}).</li>
 * </ul>
 *
 * <p>The invariants (validated by {@link #verify()} and, when {@link #VERIFY} is
 * enabled, after every mutation) are: every non-top node has a parent that lists
 * it as a child; an expanded node's run holds exactly one node per existence-mask
 * bit; and each child's {@link SectionPos} is its parent's corresponding octree
 * child. A child slot the existence mask reports empty is guaranteed absent, so it
 * is never materialized or requested.
 *
 * <p>A node only ever materializes the children its existence mask marks present,
 * so expansion allocates a run of exactly {@link NodeStore#childCount(int)} nodes.
 * The freshly created children are requests until their own geometry is attached,
 * at which point they may in turn be expanded. Pure CPU state; single-threaded
 * (the node-manager thread), not synchronized.
 */
public final class NodeManager {

    /**
     * When {@code true}, {@link #verify()} runs after every structural mutation to
     * catch tree-corruption bugs early, mirroring Voxy shipping with its node
     * verification on. Left {@code false} in normal builds for performance.
     */
    static final boolean VERIFY = false;

    private final NodeStore store;

    /** Live top nodes keyed by their packed level-{@link SectionPos#MAX_LEVEL} section id. */
    private final Map<Long, Integer> topNodes = new HashMap<>();

    // ===============================================================
    // Construction
    // ===============================================================

    public NodeManager(int initialCapacity) {
        this.store = new NodeStore(initialCapacity);
    }

    /** @return the backing node store, whose GPU mirror the traversal uploads. */
    public NodeStore store() {
        return store;
    }

    // ===============================================================
    // Top Nodes (render-distance roots)
    // ===============================================================

    /**
     * Inserts a top-level root at a coarsest-level section, or returns the existing
     * node if one is already present. Called by the render-distance tracker as the
     * camera moves.
     *
     * @param pos a section at level {@link SectionPos#MAX_LEVEL}.
     * @return the top node's id.
     * @throws IllegalArgumentException if {@code pos} is not at the top level.
     */
    public int insertTopNode(SectionPos pos) {
        if (pos.level() != SectionPos.MAX_LEVEL) {
            throw new IllegalArgumentException(
                    "Top node must be at level " + SectionPos.MAX_LEVEL + ": " + pos);
        }
        Long key = pos.toLong();
        Integer existing = topNodes.get(key);
        if (existing != null) {
            return existing;
        }
        int id = store.allocate();
        store.setSection(id, pos);
        store.setParent(id, NodeStore.NO_NODE);
        topNodes.put(key, id);
        maybeVerify();
        return id;
    }

    /**
     * Removes a top-level root and frees its whole subtree.
     *
     * @param pos the top section to remove.
     * @return {@code true} if a node was removed.
     */
    public boolean removeTopNode(SectionPos pos) {
        Integer id = topNodes.remove(pos.toLong());
        if (id == null) {
            return false;
        }
        collapse(id);            // frees every descendant, returning this node to a leaf
        store.freeRun(id, 1);    // then free the root itself (allocated as a size-1 run)
        maybeVerify();
        return true;
    }

    public boolean hasTopNode(SectionPos pos) {
        return topNodes.containsKey(pos.toLong());
    }

    public int topNodeCount() {
        return topNodes.size();
    }

    /**
     * Visits every current top node's id, e.g. to seed the GPU traversal's first
     * frontier.
     *
     * @param consumer receives each top node id.
     */
    public void forEachTopNode(java.util.function.IntConsumer consumer) {
        for (int id : topNodes.values()) {
            consumer.accept(id);
        }
    }

    // ===============================================================
    // Geometry
    // ===============================================================

    /**
     * Attaches a built section's geometry to a node, fulfilling its request. The
     * existence mask &mdash; which of the node's eight children are non-empty &mdash;
     * comes from the built section and governs any later {@link #expand(int)}.
     *
     * @param id            the node.
     * @param geometryId    the geometry id of the uploaded mesh, or
     *                      {@link NodeStore#NO_GEOMETRY} for an empty (but valid) build.
     * @param existenceMask the eight-bit child-existence mask from the build.
     * @throws IllegalStateException if the node is expanded and the new mask differs
     *                               from the current one (collapse it first, since
     *                               the materialized run is sized to the old mask).
     */
    public void attachGeometry(int id, int geometryId, int existenceMask) {
        int mask = existenceMask & 0xFF;
        if (store.isExpanded(id) && mask != store.existenceMask(id)) {
            throw new IllegalStateException(
                    "Cannot change the existence mask of an expanded node " + id
                            + "; collapse it before re-attaching geometry");
        }
        store.setGeometry(id, geometryId);
        store.setExistenceMask(id, mask);
        maybeVerify();
    }

    /** @return {@code true} if the node has no geometry yet (an in-flight request placeholder). */
    public boolean isRequest(int id) {
        return !store.hasGeometry(id);
    }

    // ===============================================================
    // Expansion / Collapse
    // ===============================================================

    /**
     * Materializes a node's existing children into a compacted run, wiring each
     * child's section and parent. Idempotent: returns the existing run base if the
     * node is already expanded. The new children are requests until their geometry
     * is attached.
     *
     * @param id the node to expand.
     * @return the base node id of the child run.
     * @throws IllegalStateException if the node is at level 0 (no finer detail) or
     *                               has no existing children to materialize.
     */
    public int expand(int id) {
        if (store.isExpanded(id)) {
            return store.expansionBase(id);
        }
        SectionPos pos = store.section(id);
        if (pos.level() == 0) {
            throw new IllegalStateException("Cannot expand a level-0 node: " + id);
        }
        int count = store.childCount(id);
        if (count == 0) {
            throw new IllegalStateException("Cannot expand node " + id + " with no existing children");
        }

        int base = store.allocateRun(count);
        int mask = store.existenceMask(id);
        int compact = 0;
        for (int slot = 0; slot < 8; slot++) {
            if ((mask & (1 << slot)) == 0) {
                continue;
            }
            int childId = base + compact;
            store.setSection(childId, pos.child(slot));
            store.setParent(childId, id);
            compact++;
        }
        store.expand(id, base);
        maybeVerify();
        return base;
    }

    /**
     * Collapses a node back to a leaf, recursively freeing its whole child subtree.
     * A no-op if the node is not expanded. Its existence mask is preserved, so it
     * can be expanded again later without another build.
     *
     * @param id the node to collapse.
     */
    public void collapse(int id) {
        if (!store.isExpanded(id)) {
            return;
        }
        int base = store.expansionBase(id);
        int count = store.childCount(id);

        // Recurse while still expanded (child() resolves through the live run),
        // then detach and free the whole run at once.
        for (int slot = 0; slot < 8; slot++) {
            int childId = store.child(id, slot);
            if (childId != NodeStore.NO_NODE) {
                collapse(childId);
            }
        }
        store.collapse(id);
        store.freeRun(base, count);
        maybeVerify();
    }

    // ===============================================================
    // Invariant Verification
    // ===============================================================

    private void maybeVerify() {
        if (VERIFY) {
            verify();
        }
    }

    /**
     * Walks the whole tree from its roots and asserts every structural invariant.
     * Intended for tests and debug builds; throws {@link IllegalStateException} on
     * the first violation.
     */
    public void verify() {
        for (Map.Entry<Long, Integer> entry : topNodes.entrySet()) {
            int id = entry.getValue();
            if (!store.isLive(id)) {
                throw new IllegalStateException("Top node " + id + " is not live");
            }
            if (store.parent(id) != NodeStore.NO_NODE) {
                throw new IllegalStateException("Top node " + id + " must have no parent");
            }
            if (store.section(id).toLong() != entry.getKey()) {
                throw new IllegalStateException("Top node " + id + " section does not match its key");
            }
            verifySubtree(id);
        }
    }

    private void verifySubtree(int id) {
        if (!store.isExpanded(id)) {
            return;
        }
        SectionPos pos = store.section(id);
        int mask = store.existenceMask(id);
        for (int slot = 0; slot < 8; slot++) {
            int childId = store.child(id, slot);
            if ((mask & (1 << slot)) == 0) {
                if (childId != NodeStore.NO_NODE) {
                    throw new IllegalStateException("Node " + id + " slot " + slot
                            + " is empty in the mask but resolved to a child");
                }
                continue;
            }
            if (!store.isLive(childId)) {
                throw new IllegalStateException("Child " + childId + " of node " + id + " is not live");
            }
            if (store.parent(childId) != id) {
                throw new IllegalStateException("Child " + childId + " does not point back to parent " + id);
            }
            if (!store.section(childId).equals(pos.child(slot))) {
                throw new IllegalStateException("Child " + childId + " section is not node " + id
                        + "'s octree child at slot " + slot);
            }
            verifySubtree(childId);
        }
    }
}
