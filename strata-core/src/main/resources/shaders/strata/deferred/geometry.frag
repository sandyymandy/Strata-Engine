#version 450

// ===============================================================
// Deferred Geometry Pass — Fragment Stage
// ===============================================================
// Writes packed surface attributes into the three G-buffer color targets:
// albedo (RGBA8 sRGB), world normal + roughness (RGBA16F), and material
// (RGBA8: metallic, AO, flags). Albedo comes from the interpolated vertex
// colour already multiplied by the albedo factor; metallic/roughness come
// from the per-draw material push constant.

layout(location = 0) in vec3 inNormal;
layout(location = 1) in vec2 inUv;
layout(location = 2) in vec4 inColor;

layout(push_constant) uniform PushConstants {
    mat4 model;
    vec4 albedoFactor;
    vec4 material; // x = metallic, y = roughness
} pc;

layout(location = 0) out vec4 outAlbedo;
layout(location = 1) out vec4 outNormalRough;
layout(location = 2) out vec4 outMaterial;

void main() {
    outAlbedo = vec4(inColor.rgb, 1.0);
    outNormalRough = vec4(normalize(inNormal) * 0.5 + 0.5, pc.material.y);
    outMaterial = vec4(pc.material.x, 1.0, 0.0, 1.0);
}
