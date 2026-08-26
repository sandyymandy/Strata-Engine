package engine.strata.common.network.context;

import engine.strata.common.util.BlockPos;
import engine.strata.common.world.block.BlockState;

// ===============================================================
// WorldSink
// ===============================================================

/**
 * Where terrain and block changes go once they have arrived.
 *
 * <p>{@code ClientWorld} satisfies this as it already stood, which is the point: a mirror
 * is defined by what it can be told, and these are the three things a server tells it.
 */
public interface WorldSink {

    void acceptChunk(int x, int y, int z, byte[] payload);

    /**
     * A position that is pure air. Sending nothing would be cheaper and is wrong: "there
     * is nothing here" and "nothing has arrived yet" look identical to a client told
     * neither, and a renderer that cannot tell them apart has to assume the pessimistic
     * one.
     */
    void acceptEmptyChunk(int x, int y, int z);

    void setState(BlockPos pos, BlockState state);
}
