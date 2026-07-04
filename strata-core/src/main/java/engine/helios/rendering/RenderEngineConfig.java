package engine.helios.rendering;

import engine.helios.backend.GraphicsApi;

// ===============================================================
// RenderEngineConfig
// ===============================================================

/**
 * Immutable configuration for bringing up the Helios render engine.
 *
 * <p>Strata Core constructs one of these and hands it to
 * {@link engine.helios.rendering.HeliosRenderEngine}. Nothing here references
 * Vulkan or GLFW types &mdash; the {@link GraphicsApi} selector is the only knob
 * that decides which windowing backend is bound behind the abstraction.
 *
 * @param api             which surface backend to drive Vulkan through.
 * @param applicationName the application name reported to the Vulkan instance.
 * @param width           initial framebuffer width in pixels.
 * @param height          initial framebuffer height in pixels.
 * @param title           window title (ignored for headless surfaces).
 * @param vsync           whether to request a FIFO (v-synced) present mode.
 * @param enableValidation whether to enable Vulkan validation layers (debug builds).
 * @param framesInFlight  number of frames the CPU may record ahead of the GPU.
 */
public record RenderEngineConfig(
        GraphicsApi api,
        String applicationName,
        int width,
        int height,
        String title,
        boolean vsync,
        boolean enableValidation,
        int framesInFlight
) {

    /**
     * Validates the configuration on construction, failing fast on nonsensical
     * values rather than deferring the error deep into device creation.
     */
    public RenderEngineConfig {
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException(
                    "RenderEngineConfig requires positive dimensions, got "
                            + width + "x" + height);
        }
        if (framesInFlight < 1 || framesInFlight > 3) {
            throw new IllegalArgumentException(
                    "framesInFlight must be in [1,3], got " + framesInFlight);
        }
        if (api == null) {
            throw new IllegalArgumentException("GraphicsApi must not be null");
        }
    }

    /**
     * Returns a sensible default configuration for a windowed GLFW+Vulkan client.
     *
     * @param title the window title.
     * @param width initial framebuffer width.
     * @param height initial framebuffer height.
     * @return a default configuration with double-buffered frames-in-flight.
     */
    public static RenderEngineConfig windowed(String title, int width, int height) {
        return new RenderEngineConfig(
                GraphicsApi.GLFW_VULKAN,
                title,
                width,
                height,
                title,
                true,
                false,
                2);
    }
}
