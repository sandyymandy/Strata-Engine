package engine.strata.core.entity.entities;

import engine.strata.core.entity.Entity;
import engine.strata.core.entity.EntityKey;
import engine.strata.core.input.Keybinds;
import engine.strata.core.world.World;

// ===============================================================
// PlayerEntity
// ===============================================================

/**
 * The local player: an {@link Entity} whose per-tick movement is driven by the
 * keybind layer and whose look angles are driven by mouse input.
 *
 * <p>This pass implements free-fly (noclip) movement so the world is walkable
 * end to end while the rigid-body physics and collision systems remain a later
 * addition. The player is the camera's focus, so moving it moves the view, and
 * the world uses the player's position to stream chunks. Block interaction
 * (place/remove raycasting) is likewise deferred with the physics/raycast
 * systems; the movement and look wiring here is what the render and world layers
 * depend on now.
 */
public final class PlayerEntity extends Entity {

    private float moveSpeed = 0.4f;
    private float boostMultiplier = 4.0f;

    // ===============================================================
    // Construction
    // ===============================================================

    public PlayerEntity(EntityKey<?> key, World world) {
        super(key, world);
        this.eyeHeight = 1.62f;
        this.noClip = true;
    }

    // ===============================================================
    // Simulation
    // ===============================================================

    @Override
    public void tick() {
        super.tick();

        float forward = 0.0f;
        float strafe = 0.0f;
        float vertical = 0.0f;

        if (Keybinds.FORWARD.isPressedTick()) forward += 1.0f;
        if (Keybinds.BACKWARD.isPressedTick()) forward -= 1.0f;
        if (Keybinds.RIGHT.isPressedTick()) strafe += 1.0f;
        if (Keybinds.LEFT.isPressedTick()) strafe -= 1.0f;
        if (Keybinds.UP.isPressedTick()) vertical += 1.0f;
        if (Keybinds.DOWN.isPressedTick()) vertical -= 1.0f;

        float speed = moveSpeed;
        if (Keybinds.FAST.isPressedTick()) {
            speed *= boostMultiplier;
        }

        if (forward != 0.0f || strafe != 0.0f || vertical != 0.0f) {
            moveRelative(forward, strafe, vertical, speed);
        }
    }

    // ===============================================================
    // Look
    // ===============================================================

    /**
     * Applies a mouse-look delta to the player's yaw and pitch. Called from the
     * client's per-frame input handling so look stays framerate-smooth while
     * movement remains on the fixed tick.
     *
     * @param dxPixels horizontal mouse movement in pixels.
     * @param dyPixels vertical mouse movement in pixels.
     * @param sensitivity degrees of rotation per pixel.
     */
    public void applyLook(float dxPixels, float dyPixels, float sensitivity) {
        addLook(dxPixels * sensitivity, -dyPixels * sensitivity);
    }

    public void setMoveSpeed(float moveSpeed) {
        this.moveSpeed = moveSpeed;
    }
}
