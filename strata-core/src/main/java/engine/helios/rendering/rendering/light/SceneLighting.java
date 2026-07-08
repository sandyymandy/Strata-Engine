package engine.helios.rendering.rendering.light;

import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

// ===============================================================
// SceneLighting
// ===============================================================

/**
 * Per-frame lighting environment consumed by the deferred lighting pass.
 *
 * <p>The deferred design keeps lighting decoupled from geometry: the geometry
 * pass writes surface attributes into the G-buffer, then a single fullscreen
 * lighting pass shades every pixel using the lights collected here. This class
 * is a mutable, reusable accumulator so Strata Core can rebuild the light set
 * each frame without allocating.
 *
 * <p>One {@link DirectionalLight} models the primary sky/sun contribution;
 * additional {@link PointLight PointLights} model local emitters. Ambient and
 * image-based terms are supplied as scalar/color environment factors.
 */
public final class SceneLighting {

    private DirectionalLight sun;
    private final List<PointLight> pointLights = new ArrayList<>();
    private final Vector3f ambientColor = new Vector3f(0.03f, 0.03f, 0.03f);
    private float exposure = 1.0f;

    // ===============================================================
    // Mutation
    // ===============================================================

    /**
     * Clears all accumulated lights, ready for a fresh frame. Retains capacity
     * so repeated frames do not reallocate the point-light list.
     */
    public void clear() {
        this.sun = null;
        this.pointLights.clear();
    }

    /**
     * Sets the primary directional (sun/moon) light for the frame.
     *
     * @param light the directional light, or {@code null} for none.
     */
    public void setSun(DirectionalLight light) {
        this.sun = light;
    }

    /**
     * Adds a point light to the frame.
     *
     * @param light the point light to add.
     */
    public void addPointLight(PointLight light) {
        this.pointLights.add(light);
    }

    /**
     * Sets the flat ambient color applied where no direct light reaches.
     *
     * @param r red component.
     * @param g green component.
     * @param b blue component.
     */
    public void setAmbient(float r, float g, float b) {
        this.ambientColor.set(r, g, b);
    }

    /**
     * Sets the tonemap exposure applied in the final present pass.
     *
     * @param exposure a positive exposure multiplier.
     */
    public void setExposure(float exposure) {
        this.exposure = Math.max(0.0001f, exposure);
    }

    // ===============================================================
    // Access
    // ===============================================================

    /** @return the primary directional light, or {@code null} if unset. */
    public DirectionalLight sun() {
        return sun;
    }

    /** @return an unmodifiable view of the frame's point lights. */
    public List<PointLight> pointLights() {
        return Collections.unmodifiableList(pointLights);
    }

    /** @return the ambient color (do not mutate). */
    public Vector3f ambientColor() {
        return ambientColor;
    }

    /** @return the tonemap exposure. */
    public float exposure() {
        return exposure;
    }

    // ===============================================================
    // Light Value Types
    // ===============================================================

    /**
     * A directional light with parallel rays (sun/moon).
     *
     * @param direction normalized direction the light travels toward.
     * @param color     linear RGB radiance.
     * @param intensity scalar radiance multiplier.
     */
    public record DirectionalLight(Vector3f direction, Vector3f color, float intensity) {
        public DirectionalLight {
            direction = new Vector3f(direction).normalize();
            color = new Vector3f(color);
        }
    }

    /**
     * A point light with inverse-square falloff clamped by a finite radius.
     *
     * @param position world-space position.
     * @param color    linear RGB radiance.
     * @param intensity scalar radiance multiplier.
     * @param radius   influence radius used to cull and bound falloff.
     */
    public record PointLight(Vector3f position, Vector3f color, float intensity, float radius) {
        public PointLight {
            position = new Vector3f(position);
            color = new Vector3f(color);
        }
    }
}
