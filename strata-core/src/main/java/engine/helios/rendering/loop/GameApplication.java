package engine.helios.rendering.loop;

import engine.helios.rendering.HeliosRenderEngine;
import engine.helios.rendering.camera.CameraView;
import engine.helios.rendering.frame.DrawList;
import engine.helios.rendering.frame.FrameContext;
import engine.helios.rendering.light.SceneLighting;

// ===============================================================
// GameApplication
// ===============================================================

/**
 * The contract a game or demo implements to run inside the engine loop.
 *
 * <p>{@link RenderLoop} owns the frame/tick cadence and calls back into this
 * interface at the appropriate points, keeping game code free of any timing,
 * windowing, or Vulkan concern. The lifecycle is:
 *
 * <ol>
 *   <li>{@link #onStart(HeliosRenderEngine)} once, after the render engine and
 *       window exist &mdash; upload meshes, build materials, activate a shader
 *       pack here.</li>
 *   <li>{@link #onTick(float)} zero or more times per frame at the fixed logic
 *       rate &mdash; advance simulation and input here.</li>
 *   <li>{@link #onFrame(FrameContext, DrawList)} once per frame inside the open
 *       geometry pass &mdash; submit the visible geometry for this frame.</li>
 *   <li>{@link #onStop()} once, during shutdown &mdash; dispose game resources.</li>
 * </ol>
 *
 * <p>The camera and lighting the renderer uses each frame are pulled from
 * {@link #camera()} and {@link #lighting()} so the game owns that state while
 * the loop decides when to read it.
 */
public interface GameApplication {

    /**
     * Called once after the render engine and window are ready, before the first
     * frame. Upload meshes, create materials, and activate a shader pack here.
     *
     * @param engine the initialized render engine.
     */
    void onStart(HeliosRenderEngine engine);

    /**
     * Called at the fixed logic rate, possibly several times per frame or not at
     * all, to advance simulation deterministically.
     *
     * @param tickSeconds the fixed timestep in seconds (constant every call).
     */
    void onTick(float tickSeconds);

    /**
     * Called once per render frame <em>before</em> the frame's command buffer is
     * recorded and submitted, on the render thread.
     *
     * <p>This is the safe point for GPU resource mutation &mdash; uploading new
     * meshes, disposing retired ones &mdash; because it runs outside the
     * acquire/record/submit window. Doing such work inside {@link #onFrame} would
     * interleave transfer submissions with the frame's own submission and can
     * corrupt the queue timeline. The default is a no-op.
     *
     * @param engine the render engine, for uploads and disposals.
     */
    default void onPreFrame(HeliosRenderEngine engine) {
    }

    /**
     * Called once per frame inside the open geometry pass to submit visible
     * geometry into the draw list.
     *
     * @param frame the active frame context (timing, camera, lighting snapshot).
     * @param draws the draw list to populate for this frame.
     */
    void onFrame(FrameContext frame, DrawList draws);

    /**
     * Called once during shutdown to release game-owned GPU and CPU resources.
     */
    void onStop();

    /**
     * @return the camera view the renderer should use for the current frame.
     */
    CameraView camera();

    /**
     * @return the scene lighting the renderer should use for the current frame.
     */
    SceneLighting lighting();
}
