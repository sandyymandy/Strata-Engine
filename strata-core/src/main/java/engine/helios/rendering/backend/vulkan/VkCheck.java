package engine.helios.rendering.backend.vulkan;

import engine.helios.rendering.util.RenderInitException;

import static org.lwjgl.vulkan.VK10.VK_SUCCESS;

// ===============================================================
// VkCheck
// ===============================================================

/**
 * Centralized {@code VkResult} validation.
 *
 * <p>Every raw Vulkan entry point that returns a {@code VkResult} is wrapped by
 * {@link #check(int, String)} so that a non-success code is turned into a
 * fail-fast {@link RenderInitException} carrying an actionable context string.
 * This keeps the "throw on failure" policy in exactly one place and out of the
 * call sites, and guarantees no Vulkan error is ever silently swallowed.
 *
 * <p>This class is intentionally package-scoped to the Vulkan backend; no code
 * outside Helios ever sees a {@code VkResult}.
 */
final class VkCheck {

    private VkCheck() {
    }

    /**
     * Asserts that a Vulkan call succeeded.
     *
     * @param result  the {@code VkResult} returned by a Vulkan entry point.
     * @param context an actionable description of the operation being performed.
     * @throws RenderInitException if {@code result != VK_SUCCESS}.
     */
    static void check(int result, String context) {
        if (result != VK_SUCCESS) {
            throw new RenderInitException(
                    "[Vulkan] - Error - " + context + " (VkResult=" + result
                            + ", " + describe(result) + ")");
        }
    }

    /**
     * Maps the most common {@code VkResult} codes to a short human string.
     *
     * @param result the raw {@code VkResult}.
     * @return a readable label, or {@code "unknown"} for uncommon codes.
     */
    static String describe(int result) {
        return switch (result) {
            case 0 -> "VK_SUCCESS";
            case 1 -> "VK_NOT_READY";
            case 2 -> "VK_TIMEOUT";
            case -1 -> "VK_ERROR_OUT_OF_HOST_MEMORY";
            case -2 -> "VK_ERROR_OUT_OF_DEVICE_MEMORY";
            case -3 -> "VK_ERROR_INITIALIZATION_FAILED";
            case -4 -> "VK_ERROR_DEVICE_LOST";
            case -7 -> "VK_ERROR_EXTENSION_NOT_PRESENT";
            case -8 -> "VK_ERROR_FEATURE_NOT_PRESENT";
            case -9 -> "VK_ERROR_INCOMPATIBLE_DRIVER";
            case 1000001003 -> "VK_SUBOPTIMAL_KHR";
            case -1000001004 -> "VK_ERROR_OUT_OF_DATE_KHR";
            case -1000000000 -> "VK_ERROR_SURFACE_LOST_KHR";
            default -> "unknown";
        };
    }
}
