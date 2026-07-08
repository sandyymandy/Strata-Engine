package engine.helios.rendering.rendering.frame;

// ===============================================================
// GeometrySubmitter
// ===============================================================

/**
 * Callback by which Strata Core submits world geometry into the deferred
 * geometry pass.
 *
 * <p>Helios owns the render loop, the G-buffer render pass, and the command
 * buffer. Once the geometry pass is open, it invokes this callback exactly once
 * per frame, handing back a {@link FrameContext} and a {@link DrawList} to fill.
 * Strata Core enqueues its visible meshes and materials; Helios then records the
 * corresponding Vulkan draw calls and runs the lighting and present passes.
 *
 * <p>This inversion of control is what lets the geometry-producing game code
 * stay completely free of Vulkan: it describes <em>what</em> to draw, never
 * <em>how</em>.
 */
@FunctionalInterface
public interface GeometrySubmitter {

    /**
     * Invoked once per frame during the open geometry pass.
     *
     * @param frame the active frame context (camera, lighting, timing).
     * @param draws the draw list to populate with visible renderables.
     */
    void submit(FrameContext frame, DrawList draws);
}
