#version 450
#extension GL_EXT_nonuniform_qualifier : require

// ===============================================================
// UI Pass — Fragment Stage
// ===============================================================
// Samples the bindless texture array (set 0) by a per-batch pushed
// index and multiplies by the vertex colour. A 1x1 white texture is
// used for solid-colour quads; glyph atlases and images use their own
// slots. Alpha blending is configured in the pipeline.

layout(set = 0, binding = 0) uniform sampler2D textures[];

layout(push_constant) uniform UiPush {
    vec2 screenSize;
    int  textureIndex;
} push;

layout(location = 0) in vec2 inUv;
layout(location = 1) in vec4 inColor;

layout(location = 0) out vec4 outColor;

void main() {
    vec4 tex = texture(textures[nonuniformEXT(push.textureIndex)], inUv);
    outColor = tex * inColor;
    if (outColor.a < 0.003) discard;
}
