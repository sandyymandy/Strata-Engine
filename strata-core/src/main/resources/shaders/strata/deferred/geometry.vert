#version 450

// ===============================================================
// Deferred Geometry Pass — Vertex Stage
// ===============================================================
// Transforms each vertex into clip space and forwards the interpolated
// surface attributes the fragment stage writes into the G-buffer. The
// interleaved input matches engine.helios.rendering.mesh.VertexLayout.
// The per-frame view-projection lives in a UBO; the per-draw model matrix
// and material factors arrive as push constants (96 bytes, within the
// guaranteed 128-byte limit).

layout(location = 0) in vec3 inPosition;
layout(location = 1) in vec3 inNormal;
layout(location = 2) in vec4 inTangent;
layout(location = 3) in vec2 inUv;
layout(location = 4) in vec4 inColor;

layout(set = 0, binding = 0) uniform CameraUniforms {
    mat4 viewProjection;
} camera;

layout(push_constant) uniform PushConstants {
    mat4 model;
    vec4 albedoFactor;
    vec4 material; // x = metallic, y = roughness
} pc;

layout(location = 0) out vec3 outNormal;
layout(location = 1) out vec2 outUv;
layout(location = 2) out vec4 outColor;

void main() {
    vec4 worldPos = pc.model * vec4(inPosition, 1.0);
    mat3 normalMatrix = mat3(pc.model);
    outNormal = normalize(normalMatrix * inNormal);
    outUv = inUv;
    outColor = inColor * pc.albedoFactor;
    gl_Position = camera.viewProjection * worldPos;
}
