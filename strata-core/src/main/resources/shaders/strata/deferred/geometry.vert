#version 450

// ===============================================================
// Deferred Geometry Pass — Vertex Stage
// ===============================================================
// Transforms each vertex into clip space and forwards the interpolated
// surface attributes the fragment stage needs to fill the G-buffer. The
// interleaved input layout matches engine.helios.rendering.mesh.VertexLayout
// (stride 64 bytes): position, normal, tangent(w=handedness), uv, color.

layout(location = 0) in vec3 inPosition;
layout(location = 1) in vec3 inNormal;
layout(location = 2) in vec4 inTangent;
layout(location = 3) in vec2 inUv;
layout(location = 4) in vec4 inColor;

layout(push_constant) uniform PushConstants {
    mat4 model;
    mat4 viewProjection;
} pc;

layout(location = 0) out vec3 outWorldPos;
layout(location = 1) out vec3 outNormal;
layout(location = 2) out vec4 outTangent;
layout(location = 3) out vec2 outUv;
layout(location = 4) out vec4 outColor;

void main() {
    vec4 worldPos = pc.model * vec4(inPosition, 1.0);
    outWorldPos = worldPos.xyz;

    // Normal matrix approximated by the model's upper-left 3x3; adequate for
    // uniform/rigid transforms. Non-uniform scale would require the inverse
    // transpose, computed on the CPU and supplied separately.
    mat3 normalMatrix = mat3(pc.model);
    outNormal = normalize(normalMatrix * inNormal);
    outTangent = vec4(normalize(normalMatrix * inTangent.xyz), inTangent.w);
    outUv = inUv;
    outColor = inColor;

    gl_Position = pc.viewProjection * worldPos;
}
