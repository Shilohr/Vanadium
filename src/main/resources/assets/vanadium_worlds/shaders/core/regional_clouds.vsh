#version 330
#extension GL_ARB_separate_shader_objects : require
#include <minecraft:dynamictransforms.glsl>
#include <minecraft:projection.glsl>
#define VANADIUM_NATIVE_WEATHER
#define cwActive 1
#define cwShape ColorModulator.xw
#define cwBlend ColorModulator.y
#define cwTime TextureMat[0].w
#define cwSeed TextureMat[1].w
#define cwCamera TextureMat[3].xyz
#define cwPixel 0.0
#include <vanadium_worlds:weather.glsl>
layout(location = 0) in vec3 Position;
layout(location = 1) in vec4 Color;
layout(location = 0) out vec3 cubePosition;
layout(location = 1) flat out float cloudLayer;
void main() {
    cloudLayer = round(Color.r * 2.0);
    vec4 weather = cwWeather(Position, 1);
    float envelope = clamp(cwShape.x * 0.75, 256.0, 512.0);
    float height = cloudLayer > 1.5 ? 0.74 : cloudLayer > 0.5 ? 0.64 : 0.38 + 0.10 * (1.0 - weather.y) + 0.10 * weather.x;
    cubePosition = Position + cwNormal(Position) * (height * envelope);
    vec3 direction = transpose(mat3(TextureMat)) * (cubePosition - TextureMat[3].xyz);
    gl_Position = ProjMat * ModelViewMat * vec4(direction, 1);
    gl_Position.z = gl_Position.w * 0.49;
}
