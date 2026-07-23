package engine.helios.physics.dynamic;

// ===============================================================
// Interactable
// ===============================================================

/**
 * Marks a {@link DynamicBody} as having a custom behaviour when the player's
 * crosshair raycast hits it and the interact key is pressed.
 *
 * <p>Register an implementation on a body via
 * {@link DynamicBody#setInteractable(Interactable)}. The default behaviour
 * (when {@code null}) is standard pickup into the hold system.
 *
 * <p>Examples:
 * <ul>
 *   <li>Dropped item — default pickup (no custom {@code Interactable} needed).</li>
 *   <li>Button prop — plays sound and sends a signal without being picked up.</li>
 *   <li>Container prop — opens an inventory screen instead of grabbing.</li>
 * </ul>
 */
@FunctionalInterface
public interface Interactable {

    /**
     * Called once when the player looks at this body and presses interact.
     *
     * @param body the body the player is interacting with.
     * @return {@code true} if the interaction was fully consumed (prevents the
     *         default pickup from also firing); {@code false} to fall through to
     *         default behaviour.
     */
    boolean onInteract(DynamicBody body);
}
