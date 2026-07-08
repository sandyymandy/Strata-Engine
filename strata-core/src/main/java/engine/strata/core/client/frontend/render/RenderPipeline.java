package engine.strata.core.client.frontend.render;

import engine.helios.rendering.rendering.frame.DrawList;
import engine.strata.core.util.CoreLogger;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

// ===============================================================
// RenderPipeline
// ===============================================================

/**
 * An ordered, named set of render stages that feed the deferred geometry pass.
 *
 * <p>The engine renders deferred, so this pipeline deliberately does <em>not</em>
 * mimic a forward multi-pass pipeline with its own clears, blends, and
 * transparency sorting &mdash; the Helios backend owns the geometry, lighting,
 * and present passes and their G-buffer transitions. What this pipeline provides
 * is structure: instead of chunk, entity, and debug draw calls being scattered
 * across the renderer, every producer registers a {@link Stage} against a
 * well-defined {@link StagePhase}, and the pipeline invokes them in a fixed,
 * documented order to populate the frame {@link DrawList}.
 *
 * <p>The result is one clear place that answers "what is drawn, and in what
 * order" each frame, while the heavy lifting of actually shading it stays in the
 * deferred backend where it belongs.
 */
public final class RenderPipeline {

    private static final Logger LOG = CoreLogger.get(RenderPipeline.class);

    private final Map<StagePhase, List<Stage>> stages = new EnumMap<>(StagePhase.class);
    private int stageCount = 0;

    // ===============================================================
    // Construction
    // ===============================================================

    public RenderPipeline() {
        for (StagePhase phase : StagePhase.values()) {
            stages.put(phase, new ArrayList<>());
        }
    }

    // ===============================================================
    // Registration
    // ===============================================================

    /**
     * Registers a stage under a phase. Stages within a phase run in registration
     * order; phases always run in their declared order.
     *
     * @param phase the phase this stage belongs to.
     * @param name  a short name for logging and debugging.
     * @param stage the stage callback.
     */
    public void register(StagePhase phase, String name, StageCallback stage) {
        stages.get(phase).add(new Stage(name, stage));
        stageCount++;
        LOG.info("[RenderPipeline] - Register - Stage '{}' registered under phase {}", name, phase);
    }

    // ===============================================================
    // Execution
    // ===============================================================

    /**
     * Runs every stage in phase then registration order, populating the draw list
     * for the frame. Called once per frame by the master renderer before the
     * draw list is handed to the deferred backend.
     *
     * @param draws        the frame draw list to populate.
     * @param partialTicks the fixed-tick interpolation factor in {@code [0,1]}.
     * @param deltaSeconds wall-clock seconds since the previous frame.
     */
    public void execute(DrawList draws, float partialTicks, float deltaSeconds) {
        for (StagePhase phase : StagePhase.ORDER) {
            for (Stage stage : stages.get(phase)) {
                stage.callback.render(draws, partialTicks, deltaSeconds);
            }
        }
    }

    /** @return the total number of registered stages across all phases. */
    public int stageCount() {
        return stageCount;
    }

    // ===============================================================
    // Types
    // ===============================================================

    /**
     * The ordered phases of a frame. Opaque world geometry is submitted first so
     * it establishes depth, then opaque entities, then debug overlays. Deferred
     * shading means there is no separate transparency phase here; translucent
     * surfaces are a later, explicitly-sorted forward add-on rather than a stage
     * squeezed into this opaque pipeline.
     */
    public enum StagePhase {
        WORLD_OPAQUE,
        ENTITIES_OPAQUE,
        DEBUG;

        static final StagePhase[] ORDER = {WORLD_OPAQUE, ENTITIES_OPAQUE, DEBUG};
    }

    /**
     * A single render stage: a producer that appends draws for the frame.
     */
    @FunctionalInterface
    public interface StageCallback {
        /**
         * Appends this stage's geometry to the frame draw list.
         *
         * @param draws        the frame draw list.
         * @param partialTicks interpolation factor in {@code [0,1]}.
         * @param deltaSeconds wall-clock seconds since the previous frame.
         */
        void render(DrawList draws, float partialTicks, float deltaSeconds);
    }

    private record Stage(String name, StageCallback callback) {
    }
}
