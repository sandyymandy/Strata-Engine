#version 450
#extension GL_EXT_nonuniform_qualifier : require

// ===============================================================
// Deferred Geometry Pass — Fragment Stage (bindless)
// ===============================================================
// Looks up the per-vertex material in the material storage buffer, samples its
// bindless albedo texture, and resolves each PBR channel as either a texture or
// a constant. The results are packed into the three G-buffer targets. Bindless
// access uses nonuniformEXT because the material index varies per fragment
// across a draw.

layout(location = 0) in vec3 inNormal;
layout(location = 1) in vec4 inTangent;
layout(location = 2) in vec2 inUv;
layout(location = 3) in flat int inMaterialIndex;

layout(set = 1, binding = 0) uniform sampler2D textures[];

struct Material {
    int albedoTex;
    int metallicTex;
    float metallicValue;
    int roughnessTex;
    float roughnessValue;
    int normalTex;
    int heightTex;
    float heightPad;
    int emissiveTex;
    float emissiveValue;
    float pad0;
    float pad1;
};

layout(set = 2, binding = 0) readonly buffer Materials {
    Material materials[];
};

layout(location = 0) out vec4 outAlbedo;
layout(location = 1) out vec4 outNormalRough;
layout(location = 2) out vec4 outMaterial;

float channel(int tex, float constant, vec2 uv) {
    if (tex >= 0) {
        return texture(textures[nonuniformEXT(tex)], uv).r;
    }
    return constant;
}

void main() {
    // Defense-in-depth: an out-of-range material index would read past the
    // material SSBO and then sample a garbage bindless texture slot, which is a
    // device-lost / driver-hang hazard. Clamp to the valid range instead.
    int matCount = materials.length();
    int safeIndex = clamp(inMaterialIndex, 0, matCount - 1);
    Material m = materials[safeIndex];

    vec4 albedo = texture(textures[nonuniformEXT(m.albedoTex)], inUv);
    if (albedo.a < 0.5) {
        discard;
    }

    float metallic = channel(m.metallicTex, m.metallicValue, inUv);
    float roughness = channel(m.roughnessTex, m.roughnessValue, inUv);
    float emissive = channel(m.emissiveTex, m.emissiveValue, inUv);

    /*
     * Materials no longer author ambient occlusion; m.heightTex holds a surface
     * displacement map in its place and nothing samples it yet. The G-buffer keeps
     * its occlusion channel, written fully unoccluded, so lighting is unchanged and
     * generated occlusion can be written here later without touching the layout.
     */
    float ao = 1.0;

    vec3 n = normalize(inNormal);
    if (m.normalTex >= 0) {
        vec3 t = normalize(inTangent.xyz);
        vec3 b = cross(n, t) * inTangent.w;
        vec3 sampled = texture(textures[nonuniformEXT(m.normalTex)], inUv).xyz * 2.0 - 1.0;
        n = normalize(mat3(t, b, n) * sampled);
    }

    outAlbedo = vec4(albedo.rgb, 1.0);
    outNormalRough = vec4(n * 0.5 + 0.5, roughness);
    outMaterial = vec4(metallic, ao, emissive, 1.0);
}
