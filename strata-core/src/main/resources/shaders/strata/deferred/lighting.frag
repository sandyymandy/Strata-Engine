#version 450

// ===============================================================
// Deferred Lighting Pass — Fragment Stage
// ===============================================================
// Reads the G-buffer, reconstructs world position from depth, and evaluates
// a Cook-Torrance metallic-roughness BRDF once per pixel for the directional
// sun plus an ambient term. Output is linear HDR radiance consumed by the
// present/tonemap pass. Point lights are intentionally omitted from this
// first pipeline and can be layered in later.

layout(location = 0) in vec2 inUv;

layout(set = 0, binding = 0) uniform sampler2D gAlbedo;
layout(set = 0, binding = 1) uniform sampler2D gNormalRough;
layout(set = 0, binding = 2) uniform sampler2D gMaterial;
layout(set = 0, binding = 3) uniform sampler2D gDepth;

layout(set = 0, binding = 4) uniform LightingUniforms {
    mat4 invViewProjection;
    vec4 cameraPos;
    vec4 sunDirection; // xyz = direction, w = intensity
    vec4 sunColor;     // rgb = colour
    vec4 ambient;      // rgb = ambient colour
} u;

layout(location = 0) out vec4 outColor;

const float PI = 3.14159265359;

float distributionGGX(vec3 n, vec3 h, float roughness) {
    float a = roughness * roughness;
    float a2 = a * a;
    float nDotH = max(dot(n, h), 0.0);
    float d = nDotH * nDotH * (a2 - 1.0) + 1.0;
    return a2 / (PI * d * d);
}

float geometrySchlickGGX(float nDotV, float roughness) {
    float r = roughness + 1.0;
    float k = (r * r) / 8.0;
    return nDotV / (nDotV * (1.0 - k) + k);
}

float geometrySmith(vec3 n, vec3 v, vec3 l, float roughness) {
    return geometrySchlickGGX(max(dot(n, v), 0.0), roughness)
         * geometrySchlickGGX(max(dot(n, l), 0.0), roughness);
}

vec3 fresnelSchlick(float cosTheta, vec3 f0) {
    return f0 + (1.0 - f0) * pow(clamp(1.0 - cosTheta, 0.0, 1.0), 5.0);
}

vec3 reconstructWorldPos(vec2 uv, float depth) {
    vec4 ndc = vec4(uv * 2.0 - 1.0, depth, 1.0);
    vec4 world = u.invViewProjection * ndc;
    return world.xyz / world.w;
}

void main() {
    float depth = texture(gDepth, inUv).r;
    if (depth >= 1.0) {
        outColor = vec4(u.ambient.rgb, 1.0);
        return;
    }

    vec3 albedo = texture(gAlbedo, inUv).rgb;
    vec4 nr = texture(gNormalRough, inUv);
    vec3 n = normalize(nr.xyz * 2.0 - 1.0);
    float roughness = nr.a;

    vec4 material = texture(gMaterial, inUv);
    float metallic = material.r;
    float ao = material.g;
    float emissive = material.b;

    vec3 worldPos = reconstructWorldPos(inUv, depth);
    vec3 v = normalize(u.cameraPos.xyz - worldPos);
    vec3 f0 = mix(vec3(0.04), albedo, metallic);

    vec3 lo = vec3(0.0);
    if (u.sunDirection.w > 0.0) {
        vec3 l = normalize(-u.sunDirection.xyz);
        vec3 h = normalize(v + l);
        vec3 radiance = u.sunColor.rgb * u.sunDirection.w;

        float ndf = distributionGGX(n, h, roughness);
        float g = geometrySmith(n, v, l, roughness);
        vec3 f = fresnelSchlick(max(dot(h, v), 0.0), f0);

        vec3 numerator = ndf * g * f;
        float denominator = 4.0 * max(dot(n, v), 0.0) * max(dot(n, l), 0.0) + 0.0001;
        vec3 specular = numerator / denominator;

        vec3 kd = (vec3(1.0) - f) * (1.0 - metallic);
        float nDotL = max(dot(n, l), 0.0);
        lo += (kd * albedo / PI + specular) * radiance * nDotL;
    }

    vec3 ambient = u.ambient.rgb * albedo * ao;
    vec3 emission = albedo * emissive;
    outColor = vec4(ambient + lo + emission, 1.0);
}
