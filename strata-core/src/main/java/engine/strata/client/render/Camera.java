package engine.strata.client.render;

import org.joml.Matrix4f;
import org.joml.Quaterniondc;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.joml.Vector4f;

import engine.helios.rendering.backend.RenderSurface;
import engine.strata.client.StrataClient;
import engine.strata.client.render.entity.CameraAttachment;
import engine.strata.client.render.entity.model.EntityRig;
import engine.strata.common.entity.Entity;
import engine.strata.common.util.Vec3d;
import engine.strata.common.util.math.AABB;
import engine.strata.common.util.math.BlockRaycast;
import engine.strata.common.world.World;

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

    /** How far the view turns per pixel, from this instance's client config. */
    public void setSensitivity(float sensitivity) {
        this.sensitivity = sensitivity;
    }
    //Planes for ClipSpace
    private final Vector3f horizontalPlane = new Vector3f(0, 0, -1);
    private final Vector3f verticalPlane = new Vector3f(0, 1, 0);

    private final Matrix4f viewMatrix = new Matrix4f();
    private final Matrix4f projectionMatrix = new Matrix4f();

    private final Frustum frustum;

    // ── Debug cull freeze ──────────────────────────────────────────────────────
    // When frozen, culling (CPU frustum + GPU occlusion) keeps using the frustum,
    // position, and view-projection captured at freeze time while rendering still
    // uses the live camera, so the frozen visible set can be inspected from any
    // angle by flying around it.
    private boolean cullFrozen = false;
    private final Frustum frozenFrustum = new Frustum();
    private final Matrix4f frozenViewProjection = new Matrix4f();
    private final Vec3d frozenPos = new Vec3d();

    public Camera(){
        this.fov = 90;
        this.Z_NEAR = 0.01f;
        this.Z_FAR = 10000.0f;
        this.frustum = new Frustum();
    }

    /**
     * Updates the camera based on an entity (the Player).
     *
     * @param partialTick The progress between game ticks (0.0 to 1.0)
     * @param attachment  what the focused entity's model says about where the camera
     *                    goes, or {@code null} for nothing. Its offset applies to the
     *                    position alone &mdash; taking a bone's rotation would turn the
     *                    player's view out from under them &mdash; and in both camera
     *                    modes, because third person orbits the same point.
     */
    public void update(Entity focusedEntity, RenderSurface window, float partialTick,
                       boolean thirdPerson, CameraAttachment attachment) {
        this.focusedEntity = focusedEntity;

        double x = lerp(partialTick, focusedEntity.prevX, focusedEntity.getPosition().getX());
        double y = lerp(partialTick, focusedEntity.prevY, focusedEntity.getPosition().getY());
        double z = lerp(partialTick, focusedEntity.prevZ, focusedEntity.getPosition().getZ());

        EntityRig.CameraAnchoring anchoring = attachment != null
                ? attachment.anchoring()
                : EntityRig.CameraAnchoring.NONE;

        /*
         * BONE replaces the eye height rather than adding to it: the bone is the eye,
         * so an artist who moves it moves the camera. DISPLACEMENT keeps eye height a
         * gameplay number and only adds what an animation did to it.
         */
        if (anchoring != EntityRig.CameraAnchoring.BONE) {
            y += focusedEntity.getEyeHeight();
        }
        if (anchoring != EntityRig.CameraAnchoring.NONE) {
            x += attachment.offset().x;
            y += attachment.offset().y;
            z += attachment.offset().z;
        }

        this.setRotation(focusedEntity.getHeadYaw(), focusedEntity.getHeadPitch());
        this.setPos((float)x, (float)y, (float)z);

        if (thirdPerson) {
            // Move camera backwards, but check for wall collisions
            float distance = attachment != null
                    ? attachment.thirdPersonDistance()
                    : EntityRig.DEFAULT.thirdPersonDistance();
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

    /**
     * Whether moving the mouse turns the player.
     *
     * <p>Off while something else is using the cursor. Turning it back on also forgets
     * where the cursor was, because the reference position is stale by then and a delta
     * measured against it would snap the view across the screen.
     */
    public void setLookEnabled(boolean enabled) {
        if (enabled != lookEnabled) {
            lookEnabled = enabled;
            firstMouse = true;
        }
    }

    private boolean lookEnabled = true;

    public void handleMouse(Entity entity) {
        if (entity == null || !lookEnabled) return;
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

    /**
     * Clamps a third-person pull-back distance so the camera stops at a wall
     * behind the player instead of clipping through it.
     *
     * <p>Casts along the same direction {@link #moveBy} would travel for a
     * negative-X call ({@code moveBy(-distance, 0, 0)} rotates the unrotated
     * offset {@code (0, 0, distance)} by the camera's orientation), so the ray
     * matches the actual pull-back path exactly.
     *
     * @param distance the desired pull-back distance in blocks.
     * @return {@code distance}, or the distance to a wall behind the player
     *         (with a small clearance buffer) if one is closer.
     */
    private float clipToSpace(float distance) {
        World world = resolveWorld();
        if (world == null) {
            return distance;
        }

        Vec3d direction = new Vec3d(0, 0, 1).rotate(this.rotation);
        BlockRaycast.RaycastResult hit = BlockRaycast.raycast(world, this.pos, direction, distance);
        if (!hit.isHit()) {
            return distance;
        }

        // Small clearance so the camera settles just off the wall rather than
        // exactly on its surface (which can still peek through at grazing angles).
        final float clearance = 0.25f;
        return (float) Math.max(0.0, hit.getDistance() - clearance);
    }

    /**
     * Resolves the active world through the client singleton, the same pattern
     * {@link #handleMouse} uses to reach the render surface. Returns {@code null}
     * before the client/world is fully constructed, which callers treat as "no
     * collision data available yet".
     */
    private World resolveWorld() {
        StrataClient client = StrataClient.getInstance();
        return client == null ? null : client.getWorld();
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
         * Vulkan-correct, reverse-Z projection. Three points:
         *  - zZeroToOne = true builds a [0,1] depth range (Vulkan) instead of the
         *    OpenGL [-1,1]; feeding [-1,1] depth into this pipeline makes geometry
         *    fail the depth test and nothing renders (a gray screen).
         *  - The near and far arguments are swapped, which maps the near plane to
         *    depth 1 and the far plane to depth 0 (reverse-Z). Combined with a
         *    floating-point depth target and a GREATER depth test, this spreads
         *    depth precision far more evenly across the view distance and removes
         *    the z-fighting that a standard [0,1] mapping suffers at range. The
         *    depth buffer is cleared to 0 (far) and the Hi-Z occlusion pass is
         *    built around the same reversed convention.
         *  - The Y axis is flipped (m11 negated) because Vulkan's clip-space Y
         *    points down relative to OpenGL, so without this the world renders
         *    upside down.
         */
        projectionMatrix.setPerspective(fov, aspectRatio, Z_FAR, Z_NEAR, true);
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
     * Tests if an AABB is visible in the culling frustum &mdash; the frozen
     * frustum when the debug cull freeze is active, otherwise the live frustum.
     */
    public boolean isAabbVisible(float minX, float minY, float minZ,
                                 float maxX, float maxY, float maxZ) {
        Frustum f = cullFrozen ? frozenFrustum : frustum;
        return f.testAabb(minX, minY, minZ, maxX, maxY, maxZ);
    }

    // ==================== Debug Cull Freeze ====================

    /**
     * Toggles the debug cull freeze. Turning it on snapshots the current frustum,
     * position, and view-projection; culling then uses that snapshot while
     * rendering continues from the live camera, so the frozen visible set can be
     * viewed from outside. Turning it off resumes live culling.
     *
     * @return the new frozen state.
     */
    public boolean toggleCullFreeze() {
        cullFrozen = !cullFrozen;
        if (cullFrozen) {
            frozenFrustum.update(projectionMatrix, viewMatrix);
            frozenViewProjection.set(projectionMatrix).mul(viewMatrix);
            frozenPos.set(pos);
        }
        return cullFrozen;
    }

    /** @return {@code true} while the debug cull freeze is active. */
    public boolean isCullFrozen() {
        return cullFrozen;
    }

    /** @return the position culling is measured from: the frozen point when frozen, else live. */
    public Vec3d getCullPos() {
        return cullFrozen ? frozenPos : pos;
    }

    /**
     * @return the view-projection used for culling: the frozen snapshot when the
     *         cull freeze is active, otherwise a fresh live product.
     */
    public Matrix4f getCullViewProjection() {
        if (cullFrozen) {
            return new Matrix4f(frozenViewProjection);
        }
        return new Matrix4f(projectionMatrix).mul(viewMatrix);
    }

    /**
     * Fills {@code out} with the eight world-space corners of the frozen view
     * frustum (three floats each, 24 total). Corner order is bit-encoded: bit 0
     * selects +X over -X, bit 1 +Y over -Y, bit 2 the near plane (reverse-Z depth
     * 1) over the far plane (depth 0). Only meaningful while {@link #isCullFrozen()}.
     *
     * @param out a 24-element array to receive the corners.
     */
    public void frozenFrustumCorners(float[] out) {
        Matrix4f inv = new Matrix4f(frozenViewProjection).invert();
        Vector4f v = new Vector4f();
        for (int i = 0; i < 8; i++) {
            float ndcX = (i & 1) == 0 ? -1.0f : 1.0f;
            float ndcY = (i & 2) == 0 ? -1.0f : 1.0f;
            float ndcZ = (i & 4) == 0 ? 0.0f : 1.0f;
            v.set(ndcX, ndcY, ndcZ, 1.0f);
            inv.transform(v);
            out[i * 3]     = v.x / v.w;
            out[i * 3 + 1] = v.y / v.w;
            out[i * 3 + 2] = v.z / v.w;
        }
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