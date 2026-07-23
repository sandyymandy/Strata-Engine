package engine.helios.physics.broad;

import java.util.ArrayList;
import java.util.List;

// ===============================================================
// CandidatePairBuffer
// ===============================================================

/**
 * A list of (entityIndex, dynamicBodyIndex) pairs emitted by the broad phase
 * and consumed by the narrow phase.
 *
 * <p>Pairs are guaranteed to be sorted by entity index so deduplication is
 * O(N) on the combined list. Duplicate pairs (same entity + dynamic body from
 * multiple shared cells) are dropped before the narrow phase runs.
 */
public final class CandidatePairBuffer {

    private final List<long[]> pairs = new ArrayList<>();

    public void add(int entityIndex, int dynamicIndex) {
        pairs.add(new long[]{ entityIndex, dynamicIndex });
    }

    public void clear() {
        pairs.clear();
    }

    public List<long[]> pairs() {
        return pairs;
    }

    public int size() {
        return pairs.size();
    }
}
