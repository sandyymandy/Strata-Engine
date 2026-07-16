#version 450

// ===============================================================
// UI Pass — Vertex Stage
// ===============================================================
// Screen-space 2-D vertices. Positions arrive in pixel coordinates
// (origin top-left, y down) and are mapped to Vulkan clip space.
// No view/projection, no perspective — this pass is orthographic by
// construction, so geometry is always finite and on-screen.

layout(location = 0) in vec2 inPos;    // pixel position (top-left origin)
layout(location = 1) in vec2 inUv;
layout(location = 2) in vec4 inColor;

layout(push_constant) uniform UiPush {
    vec2 screenSize;   // (width, height) in pixels
    int  textureIndex; // bindless slot (fragment stage)
} push;

layout(location = 0) out vec2 outUv;
layout(location = 1) out vec4 outColor;

void main() {
    // pixel -> NDC. Vulkan clip space: x right in [-1,1], y down in [-1,1].
    float ndcX = (inPos.x / push.screenSize.x) * 2.0 - 1.0;
    float ndcY = (inPos.y / push.screenSize.y) * 2.0 - 1.0;
    gl_Position = vec4(ndcX, ndcY, 0.0, 1.0);
    outUv    = inUv;
    outColor = inColor;
}
