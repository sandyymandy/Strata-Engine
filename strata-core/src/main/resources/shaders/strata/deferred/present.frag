#version 450

// ===============================================================
// Present / Tonemap Pass — Fragment Stage
// ===============================================================
// Consumes the linear HDR radiance produced by the lighting pass, applies
// exposure and ACES filmic tonemapping, and writes the result to the
// swapchain image. The swapchain uses an sRGB format, so only the tonemapped
// linear value is emitted (the format applies the sRGB OETF on write).

layout(location = 0) in vec2 inUv;

layout(set = 0, binding = 0) uniform sampler2D hdrColor;

layout(push_constant) uniform PresentParams {
    float exposure;
} params;

layout(location = 0) out vec4 outColor;

vec3 acesFilmic(vec3 x) {
    const float a = 2.51;
    const float b = 0.03;
    const float c = 2.43;
    const float d = 0.59;
    const float e = 0.14;
    return clamp((x * (a * x + b)) / (x * (c * x + d) + e), 0.0, 1.0);
}

void main() {
    vec3 hdr = texture(hdrColor, inUv).rgb * params.exposure;
    outColor = vec4(acesFilmic(hdr), 1.0);
}
