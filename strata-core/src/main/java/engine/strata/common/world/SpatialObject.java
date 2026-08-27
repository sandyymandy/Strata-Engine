package engine.strata.common.world;

import engine.strata.common.util.Transform;
import engine.strata.common.util.Vec3d;
import engine.strata.common.util.Vec3f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * The base class for any physical object in the 3D world.
 * Handles Position, Rotation and Scale.
 */
public abstract class SpatialObject {

    // Transform
    protected final Transform transform = new Transform();

    /**
     * Called every game tick. Override for logic.
     */
    public void tick() {
    }

    // ===============================================================
    // Transform Utils
    // ===============================================================

    public void setPosition(double x, double y, double z) {
        this.getPosition().set(x, y, z);
    }

    public void setPosition(Vec3d vec3d) {
        this.getPosition().set(vec3d);
    }

    public void move(float dx, float dy, float dz) {
        this.getPosition().set(this.getPosition().add(dx, dy, dz));
    }

    /**
     * Sets rotation using a Quaternion.
     */
    public void setRotation(Quaternionf quaternion) {
        this.getRotation().set(quaternion);
    }

    /**
     * Sets rotation from Euler angles in Radians.
     * Uses XYZ rotation order.
     */
    public void setRotation(float x, float y, float z) {
        this.getRotation().rotationXYZ(x, y, z);
    }

    /**
     * Sets rotation from Euler angles in Degrees (helper).
     */
    public void setRotationDegrees(float x, float y, float z) {
        this.getRotation().rotationXYZ(
                (float) Math.toRadians(x),
                (float) Math.toRadians(y),
                (float) Math.toRadians(z));
    }

    /**
     * Rotates by Euler angles in radians (adds to current rotation).
     */
    public void rotate(float x, float y, float z) {
        this.getRotation().rotateXYZ(x, y, z);
    }

    /**
     * Rotates by Euler angles in degrees (adds to current rotation).
     */
    public void rotateDegrees(float x, float y, float z) {
        this.getRotation().rotateXYZ(
                (float) Math.toRadians(x),
                (float) Math.toRadians(y),
                (float) Math.toRadians(z));
    }

    /**
     * Gets the rotation as Euler angles (pitch, yaw, roll) in radians.
     * Extracted from the current quaternion.
     */
    public Vec3f getEulerAngles() {
        Vector3f euler = this.getRotation().getEulerAnglesXYZ(new Vector3f());
        return new Vec3f(euler.x, euler.y, euler.z);
    }

    public void setScale(float s) {
        this.getScale().set(s, s, s);
    }

    public void setScale(float x, float y, float z) {
        this.getScale().set(x, y, z);
    }

    /**
     * Gets the forward direction vector of this object.
     * Useful for moving "forward" regardless of rotation.
     */
    public Vector3f getForwardVector() {
        return this.getRotation().transform(new Vector3f(0, 0, -1));
    }

    /**
     * Gets the right direction vector of this object.
     */
    public Vector3f getRightVector() {
        return this.getRotation().transform(new Vector3f(1, 0, 0));
    }

    /**
     * Gets the up direction vector of this object.
     */
    public Vector3f getUpVector() {
        return this.getRotation().transform(new Vector3f(0, 1, 0));
    }

    // ===============================================================
    // Getters
    // ===============================================================

    public Vec3d getPosition() { return transform.getPosition(); }
    public Quaternionf getRotation() { return transform.getRotation(); }
    public Vec3f getScale() { return transform.getScale(); }
}