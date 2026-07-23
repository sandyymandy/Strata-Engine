#version 450

// ===============================================================
// Deferred Geometry Pass — Vertex Stage (bindless)
// ===============================================================
// Transforms each vertex to clip space and forwards the surface attributes the
// fragment stage needs to sample its bindless material. The interleaved input
// matches engine.helios.rendering.mesh.VertexLayout — the compact Phase 2b format
// (position, normal, uv, material index). The per-vertex tangent is no longer
// stored; a stable tangent is reconstructed here from the world-space normal,
// which is exactly as correct as the old constant placeholder for axis-aligned
// voxel faces. The vertex-to-fragment interface is unchanged, so the fragment
// stage is untouched. Per-frame view-projection is a UBO; the per-draw model
// matrix is the sole push constant.

layout(location = 0) in vec3 inPosition;
layout(location = 1) in vec3 inNormal;
layout(location = 2) in vec2 inUv;
layout(location = 3) in float inMaterial; // material index (integer encoded as float)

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
    vec3 n = normalize(normalMatrix * inNormal);
    outNormal = n;

    // Reconstruct a stable tangent orthogonal to the normal. A reference axis not
    // parallel to the normal is chosen, then Gram-Schmidt gives an orthonormal
    // tangent with a fixed handedness of +1 (matching the old placeholder).
    vec3 ref = abs(n.y) > 0.99 ? vec3(1.0, 0.0, 0.0) : vec3(0.0, 1.0, 0.0);
    vec3 t = normalize(ref - n * dot(ref, n));
    outTangent = vec4(t, 1.0);

    outUv = inUv;
    outMaterialIndex = int(inMaterial + 0.5);
    gl_Position = camera.viewProjection * worldPos;
}
