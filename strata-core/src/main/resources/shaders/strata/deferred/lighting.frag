#version 450

// ===============================================================
// Deferred Lighting Pass — Fragment Stage
// ===============================================================
// Reads the G-buffer, reconstructs world position from depth, and evaluates a
// Cook-Torrance metallic-roughness BRDF once per pixel for the directional sun
// and every point light, plus an ambient term. Output is linear HDR radiance
// consumed by the present/tonemap pass.

layout(location = 0) in vec2 inUv;

layout(set = 0, binding = 0) uniform sampler2D gAlbedo;
layout(set = 0, binding = 1) uniform sampler2D gNormalRough;
layout(set = 0, binding = 2) uniform sampler2D gMaterial;
layout(set = 0, binding = 3) uniform sampler2D gDepth;

const int MAX_POINT_LIGHTS = 64;

struct PointLight {
    vec4 positionRadius;  // xyz = world position, w = radius
    vec4 colorIntensity;  // rgb = color, a = intensity
};

layout(set = 0, binding = 4) uniform LightingUniforms {
    mat4 invViewProjection;
    vec4 cameraPos;       // xyz = camera world position
    vec4 sunDirection;    // xyz = direction, w = intensity
    vec4 sunColor;        // rgb = color
    vec4 ambientColor;    // rgb = ambient
    int  pointLightCount;
    PointLight pointLights[MAX_POINT_LIGHTS];
} u;

layout(location = 0) out vec4 outColor;

const float PI = 3.14159265359;

// ===============================================================
// Cook-Torrance BRDF terms
// ===============================================================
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

// ===============================================================
// World-position reconstruction from depth
// ===============================================================
vec3 reconstructWorldPos(vec2 uv, float depth) {
    vec4 ndc = vec4(uv * 2.0 - 1.0, depth, 1.0);
    vec4 world = u.invViewProjection * ndc;
    return world.xyz / world.w;
}

vec3 evaluateLight(vec3 radiance, vec3 l, vec3 n, vec3 v,
                   vec3 albedo, float metallic, float roughness, vec3 f0) {
    vec3 h = normalize(v + l);
    float ndf = distributionGGX(n, h, roughness);
    float g = geometrySmith(n, v, l, roughness);
    vec3 f = fresnelSchlick(max(dot(h, v), 0.0), f0);

    vec3 numerator = ndf * g * f;
    float denominator = 4.0 * max(dot(n, v), 0.0) * max(dot(n, l), 0.0) + 0.0001;
    vec3 specular = numerator / denominator;

    vec3 kd = (vec3(1.0) - f) * (1.0 - metallic);
    float nDotL = max(dot(n, l), 0.0);
    return (kd * albedo / PI + specular) * radiance * nDotL;
}

void main() {
    float depth = texture(gDepth, inUv).r;
    if (depth >= 1.0) {
        // Background: emit ambient only so the sky/clear stays stable.
        outColor = vec4(u.ambientColor.rgb, 1.0);
        return;
    }

    vec4 albedoSample = texture(gAlbedo, inUv);
    vec3 albedo = albedoSample.rgb;
    float emissiveMask = albedoSample.a;

    vec4 nr = texture(gNormalRough, inUv);
    vec3 n = normalize(nr.xyz * 2.0 - 1.0);
    float roughness = nr.a;

    vec4 material = texture(gMaterial, inUv);
    float metallic = material.r;
    float ao = material.g;

    vec3 worldPos = reconstructWorldPos(inUv, depth);
    vec3 v = normalize(u.cameraPos.xyz - worldPos);

    vec3 f0 = mix(vec3(0.04), albedo, metallic);
    vec3 lo = vec3(0.0);

    // Directional sun.
    if (u.sunDirection.w > 0.0) {
        vec3 l = normalize(-u.sunDirection.xyz);
        vec3 radiance = u.sunColor.rgb * u.sunDirection.w;
        lo += evaluateLight(radiance, l, n, v, albedo, metallic, roughness, f0);
    }

    // Point lights with radius-bounded inverse-square falloff.
    for (int i = 0; i < u.pointLightCount && i < MAX_POINT_LIGHTS; ++i) {
        vec3 lp = u.pointLights[i].positionRadius.xyz;
        float radius = u.pointLights[i].positionRadius.w;
        vec3 toLight = lp - worldPos;
        float dist = length(toLight);
        if (dist > radius) {
            continue;
        }
        vec3 l = toLight / max(dist, 0.0001);
        float attenuation = clamp(1.0 - (dist / radius), 0.0, 1.0);
        attenuation *= attenuation / (dist * dist + 1.0);
        vec3 radiance = u.pointLights[i].colorIntensity.rgb
                      * u.pointLights[i].colorIntensity.a * attenuation;
        lo += evaluateLight(radiance, l, n, v, albedo, metallic, roughness, f0);
    }

    vec3 ambient = u.ambientColor.rgb * albedo * ao;
    vec3 color = ambient + lo + albedo * emissiveMask;

    outColor = vec4(color, 1.0);
}
