#version 330
#extension GL_ARB_separate_shader_objects : require
#include <minecraft:dynamictransforms.glsl>
#include <vanadium_worlds:solar.glsl>
layout(location = 0) in vec3 sunRay;
layout(location = 0) out vec4 fragColor;
void main() {
    vec3 ray = normalize(sunRay);
    vec4 solar = cpSolarImage(ModelOffset, ray, 0.25 * dFdx(ray), 0.25 * dFdy(ray));
    if (solar.a <= 0.0) discard;
    // The native sky target has no HDR exposure. Keep every emissive face bright
    // in its display range; Photon's separate HDR path supplies its own tonemapping.
    float facet = smoothstep(0.12, 1.0, solar.r / solar.a);
    vec3 color = mix(vec3(1.0, 0.78, 0.48), vec3(1.0, 1.0, 0.96), facet);
    fragColor = vec4(color, solar.a * ColorModulator.a);
}
