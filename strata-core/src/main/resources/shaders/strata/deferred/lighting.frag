#version 450

// ===============================================================
// Deferred Lighting Pass — Fragment Stage
// ===============================================================
// Reads the G-buffer, reconstructs world position from depth, and evaluates
// a Cook-Torrance metallic-roughness PBR BRDF for the directional sun plus a
// hemisphere ambient term. Sky pixels (reverse-Z far depth == 0.0) render a
// procedural sky gradient with a sun disc. Output is linear HDR consumed by the
// present/tonemap pass.

layout(location = 0) in vec2 inUv;

layout(set = 0, binding = 0) uniform sampler2D gAlbedo;
layout(set = 0, binding = 1) uniform sampler2D gNormalRough;
layout(set = 0, binding = 2) uniform sampler2D gMaterial;
layout(set = 0, binding = 3) uniform sampler2D gDepth;

layout(set = 0, binding = 4) uniform LightingUniforms {
    mat4 invViewProjection;
    vec4 cameraPos;
    vec4 sunDirection;  // xyz = toward-sun direction (normalised), w = intensity
    vec4 sunColor;      // rgb = colour
    vec4 ambient;       // rgb = sky-zenith ambient
} u;

layout(location = 0) out vec4 outColor;

const float PI = 3.14159265359;

// ── PBR helpers ───────────────────────────────────────────────────────────────

float distributionGGX(vec3 n, vec3 h, float roughness) {
    float a  = roughness * roughness;
    float a2 = a * a;
    float d  = max(dot(n, h), 0.0);
    float dd = d * d * (a2 - 1.0) + 1.0;
    return a2 / (PI * dd * dd);
}

float geometrySchlickGGX(float cosTheta, float roughness) {
    float r = roughness + 1.0;
    float k = (r * r) / 8.0;
    return cosTheta / (cosTheta * (1.0 - k) + k);
}

float geometrySmith(vec3 n, vec3 v, vec3 l, float roughness) {
    return geometrySchlickGGX(max(dot(n, v), 0.0), roughness)
         * geometrySchlickGGX(max(dot(n, l), 0.0), roughness);
}

vec3 fresnelSchlick(float cosTheta, vec3 f0) {
    return f0 + (1.0 - f0) * pow(clamp(1.0 - cosTheta, 0.0, 1.0), 5.0);
}

// ── World-position reconstruction ─────────────────────────────────────────────

vec3 reconstructWorldPos(vec2 uv, float depth) {
    vec4 ndc   = vec4(uv * 2.0 - 1.0, depth, 1.0);
    vec4 world = u.invViewProjection * ndc;
    return world.xyz / world.w;
}

// ── Procedural sky ────────────────────────────────────────────────────────────

/**
 * Reconstructs the view-ray direction for a sky pixel and returns a simple
 * atmospheric sky colour:
 *   - A vertical gradient from a deep blue zenith to a pale horizon.
 *   - A specular sun disc.
 *
 * The view ray is rebuilt from the NDC position using the inverse
 * view-projection matrix so the sky follows the camera exactly.
 */
vec3 skyColor(vec2 uv) {
    // Reconstruct view-ray direction from NDC.
    vec4 ndc = vec4(uv * 2.0 - 1.0, 0.5, 1.0);
    vec4 worldDir4 = u.invViewProjection * ndc;
    vec3 ray = normalize(worldDir4.xyz / worldDir4.w - u.cameraPos.xyz);

    // Vertical gradient — t=1 at zenith (ray.y == 1), t=0 at horizon.
    float t = clamp(ray.y, 0.0, 1.0);
    float horizonBlend = pow(1.0 - t, 4.0);

    vec3 zenith  = vec3(0.10, 0.32, 0.72);   // deep sky blue
    vec3 horizon = vec3(0.62, 0.78, 0.94);   // pale blue horizon
    vec3 sky = mix(zenith, horizon, horizonBlend);

    // Below-horizon ground colour (very faint blue-grey).
    if (ray.y < 0.0) {
        float below = clamp(-ray.y * 8.0, 0.0, 1.0);
        sky = mix(sky, vec3(0.14, 0.14, 0.16), below);
    }

    // Sun disc + corona.
    vec3 sunDir = normalize(-u.sunDirection.xyz);
    float sunDot = max(dot(ray, sunDir), 0.0);
    float disc   = smoothstep(0.9995, 0.9999, sunDot);   // sharp disc
    float corona = pow(sunDot, 64.0) * 0.25;             // soft halo
    sky += u.sunColor.rgb * (disc + corona) * u.sunDirection.w;

    return sky;
}

// ── Main ──────────────────────────────────────────────────────────────────────

void main() {
    float depth = texture(gDepth, inUv).r;

    // Sky pixel — no geometry wrote here, so depth holds the reverse-Z far
    // clear value of 0. Draw the procedural sky and skip the G-buffer read.
    if (depth <= 0.0) {
        outColor = vec4(skyColor(inUv), 1.0);
        return;
    }

    // ── G-buffer unpack ───────────────────────────────────────────────────────
    vec3  albedo    = texture(gAlbedo, inUv).rgb;
    vec4  nr        = texture(gNormalRough, inUv);
    vec3  n         = normalize(nr.xyz * 2.0 - 1.0);
    float roughness = max(nr.a, 0.04);   // clamp to avoid NaN at roughness=0

    vec4  mat      = texture(gMaterial, inUv);
    float metallic = mat.r;
    float ao       = mat.g;
    float emissive = mat.b;

    vec3 worldPos = reconstructWorldPos(inUv, depth);
    vec3 v        = normalize(u.cameraPos.xyz - worldPos);
    vec3 f0       = mix(vec3(0.04), albedo, metallic);

    // ── Directional (sun) lighting ────────────────────────────────────────────
    vec3 lo = vec3(0.0);
    if (u.sunDirection.w > 0.0) {
        vec3  l        = normalize(-u.sunDirection.xyz);
        vec3  h        = normalize(v + l);
        vec3  radiance = u.sunColor.rgb * u.sunDirection.w;
        float nDotL    = max(dot(n, l), 0.0);

        float ndf     = distributionGGX(n, h, roughness);
        float g       = geometrySmith(n, v, l, roughness);
        vec3  f       = fresnelSchlick(max(dot(h, v), 0.0), f0);

        vec3  spec    = (ndf * g * f) /
                        (4.0 * max(dot(n, v), 0.0) * max(nDotL, 0.0) + 0.0001);
        vec3  kd      = (vec3(1.0) - f) * (1.0 - metallic);

        lo += (kd * albedo / PI + spec) * radiance * nDotL;
    }

    // ── Hemisphere ambient ────────────────────────────────────────────────────
    // Sky contributes from the upper hemisphere, a warm ground bounce from below.
    // This gives shaded side/bottom faces a visible, coloured ambient rather
    // than going pure black.
    vec3 skyAmbient    = u.ambient.rgb;            // sky zenith (set by Java)
    vec3 groundAmbient = vec3(0.06, 0.055, 0.04); // warm earth bounce

    float upFactor   = n.y * 0.5 + 0.5;  // 1.0 for top face, 0.5 for side, 0.0 for bottom
    vec3  hemiAmbient = mix(groundAmbient, skyAmbient, upFactor);

    // Fresnel-tinted ambient specular approximation.
    vec3  ambientF  = fresnelSchlick(max(dot(n, v), 0.0), f0);
    vec3  kd_amb    = (vec3(1.0) - ambientF) * (1.0 - metallic);
    vec3  ambient   = (kd_amb * albedo + ambientF * 0.1) * hemiAmbient * ao;

    // ── Emissive ──────────────────────────────────────────────────────────────
    vec3 emission = albedo * emissive;

    outColor = vec4(ambient + lo + emission, 1.0);
}
