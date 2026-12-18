#ifndef VANADIUM_REGIONAL_WEATHER
#define VANADIUM_REGIONAL_WEATHER
uniform sampler2D vanadium_weatherTex;
#ifndef VANADIUM_NATIVE_WEATHER
uniform int cwActive;
uniform vec2 cwShape;
uniform float cwBlend;
uniform float cwTime;
uniform float cwSeed;
uniform vec3 cwCamera;
uniform float cwPixel;
#endif
const vec3 cwAxis = vec3(0.57735026919);

vec3 cwNormal(vec3 p) {
    float c = cwShape.x - cwShape.y;
    vec3 n = p - clamp(p, -c, c);
    return dot(n, n) > 1e-8 ? normalize(n) : normalize(p);
}
vec3 cwFoot(vec3 p) {
    float c = cwShape.x - cwShape.y;
    vec3 q = abs(p) - c;
    float h = length(max(q, 0.0)) + min(max(q.x, max(q.y, q.z)), 0.0) - cwShape.y;
    return p - cwNormal(p) * h;
}
float cwAltitude(vec3 p) {
    vec3 q = abs(p) - (cwShape.x - cwShape.y);
    return length(max(q, 0.0)) + min(max(q.x, max(q.y, q.z)), 0.0) - cwShape.y;
}
vec4 cwBilinear(ivec2 cell, vec2 f) {
    return mix(mix(texelFetch(vanadium_weatherTex, cell, 0), texelFetch(vanadium_weatherTex, cell + ivec2(1, 0), 0), f.x),
        mix(texelFetch(vanadium_weatherTex, cell + ivec2(0, 1), 0), texelFetch(vanadium_weatherTex, cell + ivec2(1, 1), 0), f.x), f.y);
}
// layer 0: low/middle/high coverage, rain; layer 1: convection, humidity, temperature, uplift.
vec4 cwWeather(vec3 p, int layer) {
    if (cwActive == 0) return layer == 0 ? vec4(0.35, 0.2, 0.2, 0) : vec4(0, 0.5, 0.5, 0);
    p = cwFoot(p);
    vec3 a = abs(p);
    int face = a.x >= a.y && a.x >= a.z ? (p.x < 0.0 ? 1 : 0)
        : a.y >= a.z ? (p.y < 0.0 ? 3 : 2) : (p.z < 0.0 ? 5 : 4);
    vec2 uv = (face < 2 ? p.yz : face < 4 ? p.xz : p.xy) / max(max(a.x, a.y), a.z);
    vec2 grid = (uv + 1.0) * 12.0;
    ivec2 cell = clamp(ivec2(floor(grid)), ivec2(0), ivec2(23));
    vec2 f = clamp(grid - vec2(cell), 0.0, 1.0);
    cell += ivec2(face * 25, layer * 25);
    return mix(cwBilinear(cell, f), cwBilinear(cell + ivec2(0, 50), f), cwBlend);
}
vec3 cwRotate(vec3 p, float angle) {
    return p * cos(angle) + cross(cwAxis, p) * sin(angle) + cwAxis * dot(cwAxis, p) * (1.0 - cos(angle));
}
// Continuous body-anchored detail, with shear between layers. It stops with the server weather clock.
vec3 cwDetail(vec3 p, float layer) {
    vec3 foot = cwFoot(p);
    float speed = 0.0007 * (1.0 + layer * 0.45);
    return cwRotate(normalize(foot) * cwShape.x, -cwTime * speed + cwSeed)
        + cwNormal(p) * length(p - foot);
}
vec3 cwVelocity(vec3 p, float layer) {
    vec3 foot = cwFoot(p);
    vec3 v = cross(cwAxis, foot) * (0.0007 * (1.0 + layer * 0.45));
    vec3 n = cwNormal(p);
    // The noise rotates the radial direction, then maps it back to the rounded cube. A normal projection
    // would change that angular velocity on flat faces and smear the cloud history near edges.
    return v - foot * (dot(v, n) / max(dot(foot, n), 0.001));
}
float cwHash(vec3 p) {
    p = fract(p * 0.1031);
    p += dot(p, p.yzx + 33.33);
    return fract((p.x + p.y) * p.z);
}
// Same detail evaluator in visible clouds, reflections and shadow passes, including Photon's prepare pass.
float cwNoise(vec3 p) {
    vec3 i = floor(p), f = fract(p);
    f = f * f * (3.0 - 2.0 * f);
    return mix(mix(mix(cwHash(i), cwHash(i + vec3(1, 0, 0)), f.x),
                   mix(cwHash(i + vec3(0, 1, 0)), cwHash(i + vec3(1, 1, 0)), f.x), f.y),
               mix(mix(cwHash(i + vec3(0, 0, 1)), cwHash(i + vec3(1, 0, 1)), f.x),
                   mix(cwHash(i + vec3(0, 1, 1)), cwHash(i + vec3(1, 1, 1)), f.x), f.y), f.z);
}
float cwShapeNoise(vec3 p, float footprint) {
#ifdef VANADIUM_NATIVE_WEATHER
    // A shell seen edge-on can span hundreds of blocks per pixel. Its original
    // billows need filtering too; filtering only the added detail leaves moire bands.
    if (footprint > 0.25) {
        float weight = 1.0 - smoothstep(0.25, 0.75, footprint);
        return weight > 0.0 ? mix(0.5, cwNoise(p), weight) : 0.5;
    }
#endif
    return cwNoise(p);
}
vec2 cwDetailLod(float distance, float footprint) {
    float reach = clamp(cwShape.x * 0.65, 320.0, 2400.0);
    vec2 lod = 1.0 - smoothstep(vec2(reach * 0.25, 48.0), vec2(reach, min(384.0, reach * 0.65)), vec2(distance));
    return lod * (1.0 - smoothstep(vec2(0.25), vec2(0.75), footprint / vec2(24.0, 4.0)));
}
float cwFootprint(vec3 p) { return length(p - cwCamera) * cwPixel; }
// Zero-mean density breakup, carried by the same sheared weather-clock coordinates as the large billows.
// Explicit footprints also work in shadow preparation; unresolved octaves do not sparkle or cost noise samples.
float cwCloudDetail(vec3 field, float shape, float distance, float footprint) {
    vec2 lod = cwDetailLod(distance, footprint);
    float detail = 0.0;
    if (lod.x > 0.0) detail += (cwNoise(field / 24.0 + 17.3) - 0.5) * 0.16 * lod.x;
    if (lod.y > 0.0) detail += (cwNoise(field / 4.0 + 61.7) - 0.5) * 0.09 * lod.y;
    // Empty regions remain empty; dense rain cores retain their deck.
    return shape + detail * smoothstep(-0.10, 0.02, shape) * (1.0 - smoothstep(0.25, 0.6, shape));
}
float cwCloudShape(vec3 p, float layer, float footprint) {
    vec4 weather = cwWeather(p, 0);
    float coverage = layer < 0.5 ? weather.x : weather.y;
    vec3 detail = cwDetail(p, layer);
    vec3 field = detail * (2000.0 / cwShape.x);
    float fieldFootprint = footprint * (2000.0 / cwShape.x);
    if (layer > 1.5) {
        field += cwAxis * dot(field, cwAxis) * 3.0;
        detail += cwAxis * dot(detail, cwAxis) * 3.0;
        return cwCloudDetail(detail, weather.z - 0.25 - cwShapeNoise(field * 0.009, fieldFootprint * 0.036) * 0.35, length(p - cwCamera), footprint);
    }
    float billows = cwShapeNoise(field * 0.005, fieldFootprint * 0.005);
    float shape = coverage - 0.30 - 0.50 * billows - 0.14 * cwShapeNoise(field * 0.02, fieldFootprint * 0.02);
    if (layer < 0.5 && weather.w > 0.0) shape = max(shape, weather.w * (0.10 + 0.18 * billows));
    return max(0.0, cwCloudDetail(detail, shape, length(p - cwCamera), footprint));
}
float cwCloudShape(vec3 p, float layer) { return cwCloudShape(p, layer, cwFootprint(p)); }
#endif
