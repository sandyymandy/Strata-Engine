package engine.strata.core.client.frontend.render;

import engine.strata.core.util.math.AABB;
import engine.helios.rendering.backend.RenderSurface;
import engine.strata.core.client.StrataClient;
import engine.strata.core.entity.Entity;
import engine.strata.core.util.Vec3d;
import org.joml.*;

import java.lang.Math;

// ===============================================================
// Camera
// ===============================================================

/**
 * The client camera. Produces the per-frame {@link Camera} the deferred
 * renderer consumes, derived from a focused {@link Entity}'s interpolated
 * position and look angles.
 *
 * <p>The camera does not own movement; it follows whatever entity it is focused
 * on (normally the player), reading that entity's eye position and yaw/pitch.
 * This keeps input and simulation in the entity/world layer and leaves the
 * camera as a pure view producer, matching the original engine's separation of a
 * camera from the entity it tracks.
 *
 * <p>The projection is built Vulkan-correct: a flipped Y and a {@code [0,1]}
 * depth range, so world geometry is not rendered upside down.
 */
public class Camera {
    private final Vec3d pos = new Vec3d();
    private final Quaternionf rotation = new Quaternionf();
    private float fov;
    private float Z_NEAR;
    private float Z_FAR;
    private float pitch;
    private float yaw;
    private final Vec3d prevPos = new Vec3d();
    private float prevPitch;
    private float prevYaw;
    private Entity focusedEntity;
    private float cameraY;
    private float lastCameraY;
    private boolean firstMouse = true;
    private double lastMouseX, lastMouseY;
    private float sensitivity = 0.15f;
    //Planes for ClipSpace
    private final Vector3f horizontalPlane = new Vector3f(0, 0, -1);
    private final Vector3f verticalPlane = new Vector3f(0, 1, 0);

    private final Matrix4f viewMatrix = new Matrix4f();
    private final Matrix4f projectionMatrix = new Matrix4f();

    private final Frustum frustum;

    public Camera(){
        this.fov = 90;
        this.Z_NEAR = 0.01f;
        this.Z_FAR = 10000.0f;
        this.frustum = new Frustum();
    }

    /**
     * Updates the camera based on an entity (the Player).
     * @param partialTick The progress between game ticks (0.0 to 1.0)
     */
    public void update(Entity focusedEntity, RenderSurface window, float partialTick, boolean thirdPerson) {
        this.focusedEntity = focusedEntity;

        double x = lerp(partialTick, focusedEntity.prevX, focusedEntity.getPosition().getX());
        double y = lerp(partialTick, focusedEntity.prevY, focusedEntity.getPosition().getY()) + focusedEntity.getEyeHeight();
        double z = lerp(partialTick, focusedEntity.prevZ, focusedEntity.getPosition().getZ());

        this.setRotation(focusedEntity.getHeadYaw(), focusedEntity.getHeadPitch());
        this.setPos((float)x, (float)y, (float)z);

        if (thirdPerson) {
            // Move camera backwards, but check for wall collisions
            float distance = 4.0f;
            float clippedDist = clipToSpace(distance);
            this.moveBy(-clippedDist, 0, 0);
        }

        updateMatrices(window);
        frustum.update(projectionMatrix, viewMatrix);

        // Store current as previous for next frame
        this.prevYaw = focusedEntity.getHeadYaw();
        this.prevPitch = focusedEntity.getHeadPitch();
        this.prevPos.set(this.pos);
        handleMouse(focusedEntity);
    }

    public void tick() {
        // Camera tick - mouse handling is done in update() method
        // Movement is now handled by PlayerEntity using rigid body physics
    }

    public void handleMouse(Entity entity) {
        if(entity == null) return;
        RenderSurface renderSurface = StrataClient.getInstance().getRenderSurface();
        double x = renderSurface.getMouseX();
        double y = renderSurface.getMouseY();

        if (firstMouse) {
            lastMouseX = x;
            lastMouseY = y;
            firstMouse = false;
        }

        float offsetX = (float) (x - lastMouseX);
        float offsetY = (float) (lastMouseY - y);
        lastMouseX = x;
        lastMouseY = y;

        entity.setHeadYaw(entity.getHeadYaw() + offsetX * sensitivity);
        entity.setHeadPitch(entity.getHeadPitch() - offsetY * sensitivity); // Adjusted sign for standard feel

        if (entity.getHeadPitch() > 89.0f) entity.setHeadPitch(89.0f);
        if (entity.getHeadPitch() < -89.0f) entity.setHeadPitch(-89.0f);
    }

    public void updateEyeHeight() {
        if (this.focusedEntity != null) {
            this.lastCameraY = this.cameraY;
            this.cameraY = this.cameraY + (this.focusedEntity.getEyeHeight() - this.cameraY) * 0.5F;
        }
    }

    private void setRotation(float yaw, float pitch) {
        this.yaw = yaw;
        this.pitch = pitch;

        // Re-calculate the planes for clipping and movement
        new Vector3f(0, 0, -1).rotate(this.rotation, horizontalPlane);
        new Vector3f(0, 1, 0).rotate(this.rotation, verticalPlane);
    }

    private float clipToSpace(float distance) {

        // Calculate cam collition
        float f = distance;

        // Example logic:
        // RayResult hit = world.raycast(this.pos, horizontalPlane.negate(), distance);
        // if (hit.type != MISS) return hit.distance;

        return f;
    }

    protected void moveBy(float x, float y, float z) {
        Vector3d offset = new Vector3d(z, y, -x).rotate((Quaterniondc) this.rotation);
        this.pos.add(offset);
    }

    private void updateMatrices(RenderSurface window) {
        // 1. Projection Matrix (Perspective)
        float fov = (float) Math.toRadians(this.fov);
        float aspectRatio = (float) window.framebufferWidth() / window.framebufferHeight();

        /*
         * Vulkan-correct projection. Two differences from the OpenGL default:
         *  - zZeroToOne = true builds a [0,1] depth range (Vulkan) instead of the
         *    OpenGL [-1,1]; feeding [-1,1] depth into this pipeline makes geometry
         *    fail the depth test and nothing renders (a gray screen).
         *  - The Y axis is flipped (m11 negated) because Vulkan's clip-space Y
         *    points down relative to OpenGL, so without this the world renders
         *    upside down.
         */
        projectionMatrix.setPerspective(fov, aspectRatio, Z_NEAR, Z_FAR, true);
        projectionMatrix.m11(projectionMatrix.m11() * -1.0f);

        // View Matrix
        viewMatrix.identity()
                .rotate((float) Math.toRadians(pitch), 1, 0, 0)
                .rotate((float) Math.toRadians(yaw), 0, 1, 0)
                .translate((float) -pos.getX(), (float) -pos.getY(), (float) -pos.getZ());
    }

    private double lerp(double pct, double start, double end) {
        return start + pct * (end - start);
    }

    // ==================== Frustum Culling Methods ====================

    /**
     * Tests if a point is visible in the camera's frustum.
     */
    public boolean isPointVisible(float x, float y, float z) {
        return frustum.testPoint(x, y, z);
    }

    /**
     * Tests if a sphere is visible in the camera's frustum.
     */
    public boolean isSphereVisible(float x, float y, float z, float radius) {
        return frustum.testSphere(x, y, z, radius);
    }

    /**
     * Tests if an AABB is visible in the camera's frustum.
     */
    public boolean isAabbVisible(float minX, float minY, float minZ,
                                 float maxX, float maxY, float maxZ) {
        return frustum.testAabb(minX, minY, minZ, maxX, maxY, maxZ);
    }

    /**
     * Tests if a cube is visible.
     * Useful for chunks (16x16x16 cubes).
     */
    public boolean isCubeVisible(float centerX, float centerY, float centerZ, float size) {
        return frustum.testCube(centerX, centerY, centerZ, size);
    }

    /**
     * Tests visibility with distance culling.
     * Combines frustum culling with max render distance.
     */
    public boolean isSphereVisibleWithDistance(float x, float y, float z, float radius,
                                               float maxDistance) {
        return frustum.testSphereWithDistance(
                x, y, z, radius,
                (float) pos.getX(), (float) pos.getY(), (float) pos.getZ(),
                maxDistance
        );
    }

    /**
     * Tests if an AABB is visible with distance culling.
     */
    public boolean isAabbVisibleWithDistance(AABB aabb,
                                             float maxDistance) {
        return frustum.testAabbWithDistance(
                aabb,
                pos.toVec3f(),
                maxDistance
        );
    }

    public void setPos(float x, float y, float z) {
        this.pos.set(x, y, z);
    }

    public Vec3d getPos() {
        return this.pos;
    }

    public Matrix4f getViewMatrix() {
        return viewMatrix;
    }

    public Matrix4f getProjectionMatrix() {
        return projectionMatrix;
    }

    public Frustum getFrustum() {
        return frustum;
    }

    public float getFov() {
        return fov;
    }

    public void setFov(float fov) {
        this.fov = fov;
    }

    public float getZNear() {
        return Z_NEAR;
    }

    public float getZFar() {
        return Z_FAR;
    }

    public float getPitch() {
        return pitch;
    }

    public float getYaw() {
        return yaw;
    }

    public Entity getFocusedEntity() {
        return focusedEntity;
    }
}