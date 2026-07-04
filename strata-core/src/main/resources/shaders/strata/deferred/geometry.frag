#version 450

// ===============================================================
// Deferred Geometry Pass — Fragment Stage
// ===============================================================
// Samples the PBR material set and writes packed surface attributes into the
// three G-buffer color targets. Layout mirrors engine.helios.backend.vulkan.
// GBuffer: albedo (RGBA8 sRGB), normal+roughness (RGBA16F), material (RGBA8).

layout(location = 0) in vec3 inWorldPos;
layout(location = 1) in vec3 inNormal;
layout(location = 2) in vec4 inTangent;
layout(location = 3) in vec2 inUv;
layout(location = 4) in vec4 inColor;

layout(set = 0, binding = 0) uniform sampler2D albedoTex;
layout(set = 0, binding = 1) uniform sampler2D normalTex;
layout(set = 0, binding = 2) uniform sampler2D metallicRoughnessTex;
layout(set = 0, binding = 3) uniform sampler2D ambientOcclusionTex;
layout(set = 0, binding = 4) uniform sampler2D emissiveTex;

layout(set = 0, binding = 5) uniform MaterialFactors {
    vec4 albedoFactor;
    vec4 emissiveFactor;
    float metallicFactor;
    float roughnessFactor;
    float alphaCutout;
    float pad;
} mat;

layout(location = 0) out vec4 outAlbedo;
layout(location = 1) out vec4 outNormalRough;
layout(location = 2) out vec4 outMaterial;

// ===============================================================
// Tangent-space normal mapping
// ===============================================================
vec3 applyNormalMap(vec3 geomNormal, vec4 geomTangent, vec2 uv) {
    vec3 n = normalize(geomNormal);
    vec3 t = normalize(geomTangent.xyz);
    vec3 b = cross(n, t) * geomTangent.w;
    vec3 sampled = texture(normalTex, uv).xyz * 2.0 - 1.0;
    mat3 tbn = mat3(t, b, n);
    return normalize(tbn * sampled);
}

void main() {
    vec4 albedo = texture(albedoTex, inUv) * mat.albedoFactor * inColor;
    if (mat.alphaCutout > 0.0 && albedo.a < mat.alphaCutout) {
        discard;
    }

    vec3 normal = applyNormalMap(inNormal, inTangent, inUv);

    vec2 mr = texture(metallicRoughnessTex, inUv).bg;
    float metallic  = mr.x * mat.metallicFactor;
    float roughness = mr.y * mat.roughnessFactor;
    float ao = texture(ambientOcclusionTex, inUv).r;
    vec3 emissive = texture(emissiveTex, inUv).rgb * mat.emissiveFactor.rgb * mat.emissiveFactor.a;

    // Albedo target carries base color; emissive strength folded into alpha as
    // a mask the lighting pass reads back for additive emission.
    outAlbedo = vec4(albedo.rgb, dot(emissive, vec3(0.333)));

    // Normal target: world-space normal encoded to [0,1], roughness in alpha.
    outNormalRough = vec4(normal * 0.5 + 0.5, roughness);

    // Material target: metallic, AO, and a reserved flags channel.
    outMaterial = vec4(metallic, ao, 0.0, 1.0);
}
