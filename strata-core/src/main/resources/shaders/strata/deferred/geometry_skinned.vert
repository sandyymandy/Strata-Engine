#version 450

// ===============================================================
// Deferred Geometry Pass — Skinned Vertex Stage
// ===============================================================
// The geometry vertex stage with four bone influences blended in before the
// model matrix. Input matches engine.helios.rendering.mesh.SkinnedVertexLayout:
// the shared attributes at the same locations, plus two packed words. The
// vertex-to-fragment interface is identical to geometry.vert, so the same
// fragment stage shades both and nothing downstream knows a vertex was skinned.
//
// A palette entry is pose * inverseBind for one bone, stored as a mat3x4 — three
// vec4 columns holding the transform's first three rows. std430 packs that in 48
// bytes, where the four padded vec3 columns of a mat4x3 would take 64. Skinning
// is therefore vec4(position, 1.0) * bone: each column dots against the vertex
// and yields one component.

layout(location = 0) in vec3 inPosition;
layout(location = 1) in vec3 inNormal;
layout(location = 2) in vec2 inUv;
layout(location = 3) in float inMaterial; // material index (integer encoded as float)
layout(location = 4) in uint inBoneIndices;  // four u8, influence 0 in the low byte
layout(location = 5) in uint inBoneWeights;  // four unorm8, same order

layout(set = 0, binding = 0) uniform CameraUniforms {
    mat4 viewProjection;
} camera;

layout(std430, set = 3, binding = 0) readonly buffer BonePalette {
    mat3x4 bones[];
} palette;

layout(push_constant) uniform PushConstants {
    mat4 model;
    int boneBase;
    int boneCount;
} pc;

layout(location = 0) out vec3 outNormal;
layout(location = 1) out vec4 outTangent;
layout(location = 2) out vec2 outUv;
layout(location = 3) out flat int outMaterialIndex;

void main() {
    vec4 position = vec4(inPosition, 1.0);
    vec4 normal = vec4(inNormal, 0.0);

    vec3 skinnedPosition = vec3(0.0);
    vec3 skinnedNormal = vec3(0.0);

    for (int i = 0; i < 4; i++) {
        float weight = float((inBoneWeights >> (i * 8)) & 0xFFu) / 255.0;
        if (weight == 0.0) {
            continue;
        }
        // Clamped because a vertex-encoded index is untrusted: reading past the
        // palette samples undefined device memory and can hang the GPU, which is
        // why the bindless material lookup clamps for the same reason.
        int bone = pc.boneBase
                + clamp(int((inBoneIndices >> (i * 8)) & 0xFFu), 0, pc.boneCount - 1);
        skinnedPosition += weight * (position * palette.bones[bone]);
        skinnedNormal += weight * (normal * palette.bones[bone]);
    }

    vec4 worldPos = pc.model * vec4(skinnedPosition, 1.0);
    vec3 n = normalize(mat3(pc.model) * skinnedNormal);
    outNormal = n;

    // A stable tangent orthogonal to the normal, reconstructed exactly as
    // geometry.vert reconstructs it so both stages hand the fragment shader the
    // same handedness.
    vec3 ref = abs(n.y) > 0.99 ? vec3(1.0, 0.0, 0.0) : vec3(0.0, 1.0, 0.0);
    vec3 t = normalize(ref - n * dot(ref, n));
    outTangent = vec4(t, 1.0);

    outUv = inUv;
    outMaterialIndex = int(inMaterial + 0.5);
    gl_Position = camera.viewProjection * worldPos;
}
