#version 450

// ===============================================================
// Fullscreen Triangle — Vertex Stage
// ===============================================================
// Emits a single oversized triangle covering the whole viewport with no vertex
// buffer bound, driven purely by gl_VertexIndex. Shared by the deferred
// lighting pass and the present/tonemap pass so both shade every pixel once.

layout(location = 0) out vec2 outUv;

void main() {
    // Three vertices produce UVs (0,0),(2,0),(0,2); the triangle's clip-space
    // coverage spans the entire [-1,1] screen with a single primitive.
    outUv = vec2((gl_VertexIndex << 1) & 2, gl_VertexIndex & 2);
    gl_Position = vec4(outUv * 2.0 - 1.0, 0.0, 1.0);
}
