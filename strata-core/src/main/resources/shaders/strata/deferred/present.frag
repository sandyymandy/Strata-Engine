#version 450

// ===============================================================
// Present / Tonemap Pass — Fragment Stage
// ===============================================================
// Consumes the linear HDR radiance produced by the lighting pass, applies
// exposure and ACES filmic tonemapping, then encodes to sRGB for the
// swapchain image. This is the only pass that writes the presented surface.

layout(location = 0) in vec2 inUv;

layout(set = 0, binding = 0) uniform sampler2D hdrColor;

layout(push_constant) uniform PresentParams {
    float exposure;
} params;

layout(location = 0) out vec4 outColor;

// ===============================================================
// ACES filmic approximation (Narkowicz 2015)
// ===============================================================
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
    vec3 mapped = acesFilmic(hdr);

    // The swapchain uses an sRGB format, which applies the OETF on write, so
    // only the tonemapped linear value is emitted here.
    outColor = vec4(mapped, 1.0);
}
