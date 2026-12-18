#version 330
#extension GL_ARB_separate_shader_objects : require
#include <minecraft:dynamictransforms.glsl>
#include <minecraft:projection.glsl>
layout(location = 0) in vec3 Position;
layout(location = 0) out vec3 sunRay;
void main() {
    vec2 disc = Position.xy;
    vec3 direction = TextureMat[1].xyz + ColorModulator.x * (disc.x * TextureMat[0].xyz + disc.y * TextureMat[2].xyz);
    sunRay = direction;
    gl_Position = ProjMat * ModelViewMat * vec4(normalize(direction) * 40.0, 1.0);
}
