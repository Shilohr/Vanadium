#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:dynamictransforms.glsl>
#include <minecraft:projection.glsl>

// The position is in the cube frame, from the center of the cube. TextureMat is packed by CubeSky as for the air:
// columns 0-2 turn the camera face frame into the cube frame, and column 3 is the camera position in the cube frame.
layout(location = 0) in vec3 Position;
layout(location = 1) in vec4 Color;

layout(location = 0) out vec4 vertexColor;
layout(location = 1) out vec3 cubePosition;

void main() {
    // On the loaded moon the proxy stays below full block terrain, preventing triangles through its stair steps.
    vec3 point = Position - (TextureMat[3].w < 0.0 ? normalize(Position) * 2.0 : vec3(0.0));
    vec3 direction = transpose(mat3(TextureMat)) * (point - TextureMat[3].xyz);
    // Retain perspective w for correct surface-position interpolation, while keeping distant bodies inside the clip volume.
    gl_Position = ProjMat * ModelViewMat * vec4(direction, 1.0);
    // Photon TAAU draws its G-buffer into the lower-left subviewport of full-sized textures.
    // The unused matrix row carries that scale without altering the body's physical frame.
    float renderScale = TextureMat[1].w;
    if (renderScale > 0.0) gl_Position.xy = gl_Position.xy * renderScale + gl_Position.w * (renderScale - 1.0);
    gl_Position.z = gl_Position.w * 0.5;
    vertexColor = Color;
    cubePosition = Position;
}
