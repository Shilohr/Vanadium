#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:dynamictransforms.glsl>
#include <vanadium_worlds:surface_detail.glsl>

// ColorModulator.x is the cube radius and z how far the camera is into orbit. ModelOffset is the direction toward the sun.
// TextureMat column 3 is the camera position in the cube frame.
layout(location = 0) in vec4 vertexColor;
layout(location = 1) in vec3 cubePosition;

layout(location = 0) out vec4 fragColor;

// The rounded edges of the cube surface have this radius, as in CubeTime.

void main() {
    float footprint = max(length(dFdx(cubePosition)), length(dFdy(cubePosition)));
    if (TextureMat[3].w < 0.0 && distance(cubePosition, TextureMat[3].xyz) < -TextureMat[3].w) discard;
    float inner = max(1.0, ColorModulator.x - ColorModulator.w);
    vec3 normal = normalize(cubePosition - clamp(cubePosition, -inner, inner));
    // The day and night of the planet follow the smooth normal. The normal of the face under the pixel, from the
    // slope of the position on the screen, shades the walls and tops of the columns against the sun. Culling leaves
    // only faces toward the camera, so the normal is turned toward it.
    vec3 view = normalize(cubePosition - TextureMat[3].xyz);
    vec3 faceNormal = normalize(cross(dFdx(cubePosition), dFdy(cubePosition)));
    faceNormal *= -sign(dot(faceNormal, view));
    vec3 albedo = vertexColor.rgb;
    cdSurface(albedo, faceNormal, cubePosition, vertexColor.a, ColorModulator.x,
        distance(cubePosition, TextureMat[3].xyz), footprint);
    vec3 sun = normalize(ModelOffset);
    float planetDay = smoothstep(-0.02, 0.15, dot(normal, sun));
    float faceDay = max(0.0, dot(faceNormal, sun));
    float day = planetDay * (0.4 + 0.6 * faceDay);
    // The night side keeps a dim blue, as under starlight.
    vec3 color = albedo * mix(vec3(0.012, 0.015, 0.022), vec3(length(ModelOffset)), day);
    // Extra radiance on the illuminated distant moon, before Photon's fog/cloud composition and bloom.
    color += albedo * vec3(0.8, 0.9, 1.0) * day * TextureMat[0].w;
    // A thin haze of air over the disc, thicker toward the rim, only on the day side.
    float rim = pow(1.0 - clamp(dot(normal, -view), 0.0, 1.0), 3.0);
    color = mix(color, vec3(0.45, 0.65, 1.0) * mix(0.15, 1.0, day), rim * 0.6 * ColorModulator.y);
    fragColor = vec4(color, ColorModulator.z);
}
