package engine.helios.physics.jolt;

// ===============================================================
// PhysicsInitException
// ===============================================================

/**
 * Thrown when the physics subsystem cannot be initialised: the Jolt native
 * runtime fails to load, the type factory cannot be created, or a physics world
 * cannot allocate its core resources.
 *
 * <p>This is an unchecked, fail-fast exception. A failure here is fatal to the
 * simulation and there is no meaningful recovery beyond fixing the environment,
 * so callers are not forced to catch it; it propagates to the boot boundary
 * where it halts startup with an actionable message.
 */
public final class PhysicsInitException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * @param message an actionable description of what failed and how to fix it.
     */
    public PhysicsInitException(String message) {
        super(message);
    }

    /**
     * @param message an actionable description of what failed and how to fix it.
     * @param cause   the underlying failure, typically a linkage error.
     */
    public PhysicsInitException(String message, Throwable cause) {
        super(message, cause);
    }
}
