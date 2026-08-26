#version 450

// ===============================================================
// Transparent Debug Overlay — Fragment Stage
// ===============================================================
// Emits a flat, pushed colour with alpha for the forward overlay pass. The
// pipeline alpha-blends this over the lit HDR target and depth-tests (reverse-Z
// GREATER) against the scene depth without writing it, so overlay surfaces are
// correctly hidden where solid geometry is in front and show through translucently
// where they are not.

layout(push_constant) uniform PushConstants {
    vec4 color;
} pc;

layout(location = 0) out vec4 outColor;

void main() {
    outColor = pc.color;
}
