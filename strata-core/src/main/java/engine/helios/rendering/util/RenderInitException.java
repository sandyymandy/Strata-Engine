package engine.helios.rendering.util;

// ===============================================================
// RenderInitException
// ===============================================================

/**
 * Fatal, unrecoverable failure while initializing or driving the Helios
 * render engine.
 *
 * <p>The Loader owns {@code StrataBootException}, but {@code strata-core}
 * cannot depend on the Loader, so Helios raises this equivalent fail-fast type
 * for any GPU, device, swapchain, shader, or pipeline setup that cannot reach a
 * valid state. In line with the engine's fail-fast directive, this is never
 * caught to attempt a silent fallback &mdash; it propagates and terminates the
 * render boot with an actionable message.
 *
 * <p>Messages should describe <em>what</em> failed and <em>what the operator
 * can do</em>, e.g.
 * {@code "[Vulkan] - Error - No device exposes a graphics+present queue; update GPU drivers"}.
 */
public class RenderInitException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public RenderInitException(String message) {
        super(message);
    }

    public RenderInitException(String message, Throwable cause) {
        super(message, cause);
    }
}
