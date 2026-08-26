#version 450

// ===============================================================
// Debug Wireframe — Fragment Stage
// ===============================================================
// Writes a constant bright, fully-emissive fragment into the G-buffer so the
// chunk geometry re-drawn in line polygon mode stands out on top of the shaded
// surfaces. It ignores the material system entirely; the emissive term makes the
// deferred lighting pass output the wire colour unmodified, so greedy-meshed quad
// edges are clearly visible regardless of scene lighting.

layout(location = 0) out vec4 outAlbedo;
layout(location = 1) out vec4 outNormalRough;
layout(location = 2) out vec4 outMaterial;

void main() {
    outAlbedo      = vec4(0.05, 1.0, 0.35, 1.0);  // bright green wire
    outNormalRough = vec4(0.5, 0.5, 1.0, 1.0);    // packed (0,0,1) normal, rough
    outMaterial    = vec4(0.0, 1.0, 1.0, 0.0);    // metallic 0, ao 1, emissive 1
}
