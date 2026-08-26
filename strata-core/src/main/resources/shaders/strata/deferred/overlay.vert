#version 450

// ===============================================================
// Transparent Debug Overlay — Vertex Stage
// ===============================================================
// Transforms world-space debug geometry (e.g. the frozen-frustum faces) into
// clip space for the forward, alpha-blended overlay pass. The vertex buffer uses
// the shared VertexLayout, but only the position is consumed here; the normal,
// uv, and material attributes are ignored.

layout(location = 0) in vec3 inPosition;

layout(set = 0, binding = 0) uniform CameraUniforms {
    mat4 viewProjection;
} camera;

void main() {
    gl_Position = camera.viewProjection * vec4(inPosition, 1.0);
}
