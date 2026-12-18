#version 330
#extension GL_ARB_separate_shader_objects : require
#include <minecraft:dynamictransforms.glsl>
#define VANADIUM_NATIVE_WEATHER
#define cwActive 1
#define cwShape ColorModulator.xw
#define cwBlend ColorModulator.y
#define cwTime TextureMat[0].w
#define cwSeed TextureMat[1].w
#define cwCamera TextureMat[3].xyz
#define cwPixel 0.0
#include <vanadium_worlds:weather.glsl>
layout(location = 0) in vec3 cubePosition;
layout(location = 1) flat in float cloudLayer;
layout(location = 0) out vec4 fragColor;
float bodyDistance(vec3 p) {
    vec3 q = abs(p) - (cwShape.x - cwShape.y);
    return length(max(q, 0.0)) + min(max(q.x, max(q.y, q.z)), 0.0) - cwShape.y;
}
void main() {
    float footprint = max(length(dFdx(cubePosition)), length(dFdy(cubePosition)));
    vec3 origin = TextureMat[3].xyz;
    vec3 delta = cubePosition - origin;
    float distance = length(delta);
    vec3 ray = delta / max(distance, 0.001);
    // Reject the far side behind the planet. Nearby real terrain draws over the sky afterwards.
    float t = 0.0;
    float floorHeight = min(-0.5, bodyDistance(origin) - 0.5);
    for (int i = 0; i < 40; ++i) {
        float gap = bodyDistance(origin + ray * t);
        if (gap < floorHeight) discard;
        t += max(1.0, gap);
        if (t >= distance) break;
    }
    vec3 n = cwNormal(cubePosition);
    vec4 weather = cwWeather(cubePosition, 0);
    float shape = max(0.0, cwCloudShape(cubePosition, cloudLayer, footprint));
    float alpha = 1.0 - exp(-shape * TextureMat[2].w * (cloudLayer > 1.5 ? 1.3 : cloudLayer > 0.5 ? 2.7 : 6.0) / max(0.3, abs(dot(n, ray))));
    if (alpha < 0.005) discard;
    float day = smoothstep(-0.12, 0.35, dot(n, normalize(ModelOffset)));
    vec3 color = mix(vec3(0.025, 0.035, 0.055), vec3(0.86, 0.89, 0.95) * ColorModulator.z, day);
    color *= 1.0 - weather.w * 0.3;
    // Give the resolved billows a soft darker interior instead of a uniformly lit close-up sheet.
    color *= 1.0 - 0.18 * cwDetailLod(distance, footprint).x * smoothstep(0.02, 0.3, shape);
    fragColor = vec4(color, alpha);
}
