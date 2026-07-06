#version 450

// ===============================================================
// Deferred Geometry Pass — Vertex Stage (bindless)
// ===============================================================
// Transforms each vertex to clip space and forwards the surface attributes the
// fragment stage needs to sample its bindless material. The interleaved input
// matches engine.helios.rendering.mesh.VertexLayout; the material index is
// carried in the x component of the colour attribute (an integer encoded as a
// float), leaving the vertex format unchanged. Per-frame view-projection is a
// UBO; the per-draw model matrix is the sole push constant.

layout(location = 0) in vec3 inPosition;
layout(location = 1) in vec3 inNormal;
layout(location = 2) in vec4 inTangent;
layout(location = 3) in vec2 inUv;
layout(location = 4) in vec4 inColor; // x = material index (float-encoded)

layout(set = 0, binding = 0) uniform CameraUniforms {
    mat4 viewProjection;
} camera;

layout(push_constant) uniform PushConstants {
    mat4 model;
} pc;

layout(location = 0) out vec3 outNormal;
layout(location = 1) out vec4 outTangent;
layout(location = 2) out vec2 outUv;
layout(location = 3) out flat int outMaterialIndex;

void main() {
    vec4 worldPos = pc.model * vec4(inPosition, 1.0);
    mat3 normalMatrix = mat3(pc.model);
    outNormal = normalize(normalMatrix * inNormal);
    outTangent = vec4(normalize(normalMatrix * inTangent.xyz), inTangent.w);
    outUv = inUv;
    outMaterialIndex = int(inColor.x + 0.5);
    gl_Position = camera.viewProjection * worldPos;
}
