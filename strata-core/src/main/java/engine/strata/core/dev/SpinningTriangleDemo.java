package engine.strata.core.dev;

import engine.helios.addon.ShaderPack;
import engine.helios.rendering.HeliosRenderEngine;
import engine.helios.rendering.camera.CameraView;
import engine.helios.rendering.frame.DrawList;
import engine.helios.rendering.frame.FrameContext;
import engine.helios.rendering.light.SceneLighting;
import engine.helios.rendering.loop.GameApplication;
import engine.helios.rendering.mesh.GpuMesh;
import engine.helios.rendering.mesh.MeshData;
import engine.helios.rendering.mesh.VertexLayout;
import engine.helios.rendering.pbr.PbrMaterial;
import engine.helios.util.HeliosLog;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

// ===============================================================
// SpinningTriangleDemo
// ===============================================================

/**
 * A minimal {@link GameApplication} that renders a single spinning triangle,
 * used to smoke-test the engine loop, window, deferred pipeline, and shader
 * resolution end to end in a developer environment.
 *
 * <p>It uploads one interleaved triangle mesh matching {@link VertexLayout},
 * activates the built-in {@link ShaderPack#DEFAULT}, and each frame rotates the
 * model transform by the accumulated angle while a single directional light lit
 * the surface. The camera is a fixed perspective looking down {@code -Z}.
 *
 * <p>This class deliberately holds no windowing or Vulkan state &mdash; it only
 * describes what to draw, exercising the same seam a real game uses.
 */
public final class SpinningTriangleDemo implements GameApplication {

    private static final HeliosLog LOG = HeliosLog.of("Demo");

    private final Matrix4f projection = new Matrix4f();
    private final Matrix4f view = new Matrix4f();
    private final Vector3f cameraPos = new Vector3f(0.0f, 0.0f, 3.0f);
    private final Matrix4f modelTransform = new Matrix4f();
    private final SceneLighting lighting = new SceneLighting();

    private GpuMesh triangle;
    private PbrMaterial material;
    private float angleRadians;
    private float previousAngleRadians;

    // ===============================================================
    // Lifecycle
    // ===============================================================

    @Override
    public void onStart(HeliosRenderEngine engine) {
        LOG.status("Start", "Uploading demo geometry and activating default shader pack");

        engine.useShaderPack(ShaderPack.DEFAULT);
        this.triangle = engine.uploadMesh(buildTriangle());
        this.material = new PbrMaterial(
                null, null, null, null, null,
                new Vector4f(0.85f, 0.30f, 0.20f, 1.0f),
                0.0f, 0.55f,
                new Vector4f(0.0f, 0.0f, 0.0f, 0.0f),
                0.0f);

        lighting.setAmbient(0.04f, 0.04f, 0.05f);
        lighting.setSun(new SceneLighting.DirectionalLight(
                new Vector3f(-0.4f, -0.7f, -0.6f),
                new Vector3f(1.0f, 0.97f, 0.92f),
                3.0f));
        lighting.setExposure(1.0f);
    }

    @Override
    public void onTick(float tickSeconds) {
        /*
         * Advance the spin at a constant angular velocity. Running in the fixed
         * tick keeps the rotation rate identical regardless of frame rate. The
         * previous angle is retained so the renderer can interpolate between the
         * last two ticks for smooth motion at any frame rate.
         */
        this.previousAngleRadians = angleRadians;
        this.angleRadians += tickSeconds * 1.2f;
        if (angleRadians > (float) (Math.PI * 2.0)) {
            angleRadians -= (float) (Math.PI * 2.0);
            this.previousAngleRadians -= (float) (Math.PI * 2.0);
        }
    }

    @Override
    public void onFrame(FrameContext frame, DrawList draws) {
        /*
         * Interpolate between the previous and current tick angle by the frame's
         * partial-tick fraction, so the triangle spins smoothly even when the
         * render rate differs from the fixed tick rate.
         */
        float interpolated = previousAngleRadians
                + (angleRadians - previousAngleRadians) * frame.partialTicks();
        modelTransform.identity().rotateY(interpolated);
        draws.draw(triangle, material, modelTransform);
    }

    @Override
    public void onStop() {
        LOG.status("Stop", "Disposing demo geometry");
        if (triangle != null) {
            triangle.dispose();
        }
    }

    // ===============================================================
    // Frame Inputs
    // ===============================================================

    @Override
    public CameraView camera() {
        /*
         * A standard perspective projection with Vulkan's Y-down clip space
         * (negated Y scale) and [0,1] depth. Rebuilt each read from the fixed
         * camera pose so the record stays an immutable snapshot.
         */
        projection.identity()
                .perspective((float) Math.toRadians(60.0f), 16.0f / 9.0f, 0.1f, 100.0f, true);
        projection.m11(projection.m11() * -1.0f);

        view.identity().lookAt(
                cameraPos,
                new Vector3f(0.0f, 0.0f, 0.0f),
                new Vector3f(0.0f, 1.0f, 0.0f));

        return new CameraView(projection, view, cameraPos, 0.1f, 100.0f);
    }

    @Override
    public SceneLighting lighting() {
        return lighting;
    }

    // ===============================================================
    // Geometry
    // ===============================================================

    /**
     * Builds a single upward-facing triangle in the interleaved
     * {@link VertexLayout} format (position, normal, tangent, uv, color).
     *
     * @return the CPU-side mesh payload for upload.
     */
    private MeshData buildTriangle() {
        int vertexCount = 3;
        ByteBuffer vertices = ByteBuffer
                .allocateDirect(vertexCount * VertexLayout.STRIDE_BYTES)
                .order(ByteOrder.nativeOrder());

        float[][] positions = {
                { 0.0f, 0.8f, 0.0f },
                { -0.8f, -0.6f, 0.0f },
                { 0.8f, -0.6f, 0.0f }
        };
        float[][] colors = {
                { 1.0f, 0.2f, 0.2f, 1.0f },
                { 0.2f, 1.0f, 0.2f, 1.0f },
                { 0.2f, 0.4f, 1.0f, 1.0f }
        };

        for (int i = 0; i < vertexCount; i++) {
            // position
            vertices.putFloat(positions[i][0]).putFloat(positions[i][1]).putFloat(positions[i][2]);
            // normal (facing +Z toward the camera)
            vertices.putFloat(0.0f).putFloat(0.0f).putFloat(1.0f);
            // tangent (xyz + handedness w)
            vertices.putFloat(1.0f).putFloat(0.0f).putFloat(0.0f).putFloat(1.0f);
            // uv
            vertices.putFloat(0.5f).putFloat(0.5f);
            // color
            vertices.putFloat(colors[i][0]).putFloat(colors[i][1])
                    .putFloat(colors[i][2]).putFloat(colors[i][3]);
        }
        vertices.flip();

        return new MeshData(vertices, null, vertexCount, 0);
    }
}
