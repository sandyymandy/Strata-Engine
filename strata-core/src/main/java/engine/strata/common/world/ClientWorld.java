package engine.strata.common.world;

import engine.strata.api.data.DataContainer;
import engine.strata.common.entity.Entity;
import engine.strata.common.entity.entities.PlayerEntity;
import engine.strata.common.network.context.WorldSink;
import engine.strata.common.util.BlockPos;
import engine.strata.common.util.CoreLogger;
import engine.strata.common.util.Vec3d;
import engine.strata.common.world.block.BlockState;
import engine.strata.common.world.chunk.Chunk;
import engine.strata.common.world.storage.ChunkTransfer;
import org.apache.logging.log4j.Logger;

// ===============================================================
// ClientWorld
// ===============================================================

/**
 * A mirror of an authoritative world: it holds what it has been told and decides
 * nothing.
 *
 * <p>The absences are the design: no terrain generation, no saving, no block behaviour.
 * Its chunks and block changes arrive from outside and applying them is the whole job —
 * a client running behaviour would be a client deciding game rules.
 *
 * <p>Voxel storage is shared with {@link ServerWorld} rather than slimmed down: one
 * implementation cannot disagree with itself about what a chunk contains.
 */
public final class ClientWorld extends World implements WorldSink {

    private static final Logger LOG = CoreLogger.get(ClientWorld.class);

    /**
     * What has arrived, for the debug readout.
     *
     * <p>Counted here rather than in whatever applies the packets, because this is what
     * a mirror is: the count of what it was told belongs with the thing holding it.
     */
    private int chunksAccepted;
    private int emptyAccepted;

    /** @return how many chunks have arrived. */
    public int chunksAccepted() {
        return chunksAccepted;
    }

    /** @return how many air positions have arrived. */
    public int emptyAccepted() {
        return emptyAccepted;
    }

    // ===============================================================
    // Construction
    // ===============================================================

    /**
     * Creates a mirror world. The seed is kept because client-side effects may key off
     * it, never to generate with.
     */
    public ClientWorld(String worldName, long seed) {
        super(worldName, seed, DataContainer.create());
        LOG.info("Mirroring world '{}'", worldName);
    }

    // ===============================================================
    // Sides
    // ===============================================================

    @Override
    public boolean isClient() {
        return true;
    }

    // ===============================================================
    // Chunk Supply
    // ===============================================================

    /** Nothing to start: a mirror's chunks are pushed to it. */
    @Override
    protected void startChunkSupply() {
    }

    /** Nothing to stop, for the same reason. */
    @Override
    protected void stopChunkSupply() {
    }

    /**
     * Deliberately empty rather than absent: the streaming pass still decides what a
     * mirror holds and releases, which is most of what it is for on this side.
     */
    @Override
    protected void requestChunk(int chunkX, int chunkY, int chunkZ) {
    }

    /** A mirror runs no block behaviour, so a moved entity interests no block. */
    @Override
    protected void afterEntityTick(Entity entity) {
    }

    /**
     * Steps the one body this side may run ahead of the server, and nothing else. Every
     * other position arrives over the connection, and integrating those would compute an
     * answer the connection is about to deliver, then disagree with it.
     *
     * <p>Held while the ground under the player has not arrived: an absent chunk reads as
     * air, so a player predicted over it falls, is corrected, and falls again. A
     * known-empty position counts as arrived — falling through it is what the server will
     * do too.
     */
    @Override
    protected void stepPhysics() {
        predictedThisTick = false;
        if (predicted == null) {
            return;
        }
        Vec3d pos = predicted.getPosition();
        if (!getChunkManager().isChunkLoadedAtWorldPos(pos.getX(), pos.getY(), pos.getZ())) {
            /* Dropped with the step that would have consumed it, or it fires seconds
             * later when the ground arrives. */
            predicted.consumeJumpRequest();
            return;
        }
        predictedThisTick = getPhysicsManager().tickBody(predicted);
        /* Stepping does not trim the cache; ticking does — once here, not once per step. */
        getPhysicsManager().trimBlockCache();
    }

    // ===============================================================
    // Prediction
    // ===============================================================

    /**
     * The player this side runs ahead of the server. Typed as {@link PlayerEntity}
     * because this package may not name anything under {@code client}; it does not need
     * to.
     */
    private PlayerEntity predicted;

    private boolean predictedThisTick;

    /** Names the player to predict, or {@code null} to go back to being told. */
    public void setPredictedPlayer(PlayerEntity player) {
        this.predicted = player;
        LOG.info("{}",
                player == null ? "disabled" : "predicting the local player");
    }

    /** @return whether the last tick actually stepped the predicted player. */
    public boolean predictedThisTick() {
        return predictedThisTick;
    }

    /**
     * Replays one already-sent input. Not a tick: entities do not tick, streaming does
     * not run, and the shape cache is not trimmed between steps.
     */
    public void replayPredicted() {
        if (predicted != null) {
            getPhysicsManager().tickBody(predicted);
        }
    }

    // ===============================================================
    // Chunks
    // ===============================================================

    /**
     * Installs a chunk the server has sent, doing what generation would have done to its
     * surroundings. Without the neighbour marks, a chunk arriving beside one already drawn
     * leaves a wall of faces the pair should have hidden.
     */
    public void acceptChunk(int x, int y, int z, byte[] payload) {
        chunksAccepted++;
        Chunk chunk = getChunkManager().getOrCreateChunk(x, y, z);
        ChunkTransfer.apply(chunk, payload);
        chunk.setGenerated(true);

        getChunkManager().updateChunkNeighbors(chunk);
        getChunkManager().enqueueRemesh(x, y, z);
        getChunkManager().markNeighborsForRemesh(x, y, z);
    }

    /**
     * Records a position the server says is pure air: a key with no chunk behind it, as
     * the authoritative world holds it. Without it every sky position looks like a chunk
     * that has not turned up, and the terrain below stays hidden waiting for it.
     */
    public void acceptEmptyChunk(int x, int y, int z) {
        emptyAccepted++;
        getChunkManager().markChunkEmpty(x, y, z);
        getChunkManager().markNeighborsForRemesh(x, y, z);
    }

    // ===============================================================
    // Blocks
    // ===============================================================

    /**
     * Applies and announces nothing: running the placement hooks here would be a
     * second opinion on a settled question.
     */
    @Override
    public void setBlock(BlockPos pos, short blockId) {
        writeBlock(pos, blockId);
    }

    /** {@inheritDoc} Applies and announces nothing, for the same reason. */
    @Override
    public void setState(BlockPos pos, BlockState state) {
        if (state == null) {
            return;
        }
        writeState(pos, state);
    }
}
