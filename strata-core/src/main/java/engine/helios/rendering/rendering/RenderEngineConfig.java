package engine.helios.rendering.rendering;

// ===============================================================
// RenderEngineConfig
// ===============================================================

/**
 * Immutable configuration for bringing up the Helios render engine.
 *
 * <p>Strata Core constructs one of these and hands it to
 * {@link HeliosRenderEngine}. Nothing here references
 * Vulkan or GLFW types &mdash;
 *
 * @param applicationName the application name reported to the Vulkan instance.
 * @param width           initial framebuffer width in pixels.
 * @param height          initial framebuffer height in pixels.
 * @param title           window title (ignored for headless surfaces).
 * @param vsync           whether to request a FIFO (v-synced) present mode.
 * @param enableValidation whether to enable Vulkan validation layers (debug builds).
 * @param framesInFlight  number of frames the CPU may record ahead of the GPU.
 */
public record RenderEngineConfig(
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
                title,
                width,
                height,
                title,
                true,
                validationRequested(),
                2);
    }

    /**
     * Whether {@code -Dstrata.validation=true} asked for the Vulkan validation layers.
     *
     * <p>Off by default because they cost real frame time, and reachable without a
     * rebuild because the failures worth catching with them &mdash; a draw reading memory
     * a transfer has not finished writing, most recently &mdash; appear as corrupt
     * geometry rather than as an error, and are otherwise diagnosed by argument.
     * Pair with {@code VK_LAYER_ENABLES=VK_VALIDATION_FEATURE_ENABLE_SYNCHRONIZATION_VALIDATION_EXT}
     * to get the synchronisation hazards specifically.
     */
    private static boolean validationRequested() {
        return Boolean.getBoolean("strata.validation");
    }
}
