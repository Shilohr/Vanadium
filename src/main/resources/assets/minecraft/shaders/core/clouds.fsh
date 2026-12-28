#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:fog.glsl>

layout(location = 0) in float vertexDistance;
layout(location = 1) in vec4 vertexColor;
layout(location = 2) in vec4 cubeClip;

layout(location = 0) out vec4 fragColor;

void main() {
    if (cubeClip.w > 0.0 && max(abs(cubeClip.x), abs(cubeClip.z)) > cubeClip.y) {
        discard;
    }
    vec4 color = vertexColor;
    float cloudsEnd = cubeClip.w > 0.0 ? min(cubeClip.w, FogCloudsEnd) : FogCloudsEnd;
    color.a *= 1.0f - linear_fog_value(vertexDistance, 0, cloudsEnd);
    fragColor = color;
}
