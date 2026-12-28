// Body-space material detail shared by the visible mesh and off-screen reflections.
// No derivatives here: callers supply the pixel footprint, including reflected/TAAU views.
#ifndef VANADIUM_SURFACE_DETAIL
#define VANADIUM_SURFACE_DETAIL
// Depressions can be deeper than the rounding. Inside the core use the nearest face
// with the same tie order as CubePlanetMath.roundedCubeSurfacePoint.
vec3 cdSurfaceNormal(vec3 p, float core) {
    vec3 n = p - clamp(p, -core, core);
    if (dot(n, n) > 1e-12) return normalize(n);
    vec3 a = abs(p);
    if (a.y >= max(a.x, a.z)) return vec3(0, p.y < 0.0 ? -1.0 : 1.0, 0);
    if (a.x >= a.z) return vec3(sign(p.x), 0, 0);
    return vec3(0, 0, sign(p.z));
}
float cdHash(vec3 p) {
    p = fract(p * 0.1031);
    p += dot(p, p.yzx + 33.33);
    return fract((p.x + p.y) * p.z);
}
// Value and analytic gradient. Quintic interpolation keeps both smooth across cells.
vec4 cdNoise(vec3 p) {
    vec3 i = floor(p), f = fract(p);
    vec3 u = f * f * f * (f * (f * 6.0 - 15.0) + 10.0);
    vec3 du = 30.0 * f * f * (f * (f - 2.0) + 1.0);
    float a = cdHash(i), b = cdHash(i + vec3(1, 0, 0)), c = cdHash(i + vec3(0, 1, 0)), d = cdHash(i + vec3(1, 1, 0));
    float e = cdHash(i + vec3(0, 0, 1)), g = cdHash(i + vec3(1, 0, 1)), h = cdHash(i + vec3(0, 1, 1)), j = cdHash(i + vec3(1));
    float x0 = mix(a, b, u.x), x1 = mix(c, d, u.x), x2 = mix(e, g, u.x), x3 = mix(h, j, u.x);
    float y0 = mix(x0, x1, u.y), y1 = mix(x2, x3, u.y);
    return vec4(mix(y0, y1, u.z) - 0.5,
        mix(mix(b - a, d - c, u.y), mix(g - e, j - h, u.y), u.z) * du.x,
        mix(x1 - x0, x3 - x2, u.z) * du.y, (y1 - y0) * du.z);
}
float cdFilter(float footprint, float cell) {
    return 1.0 - smoothstep(0.25, 0.75, footprint / cell);
}
void cdSurface(inout vec3 albedo, inout vec3 normal, vec3 p, float land, float radius, float distance, float footprint) {
    float reach = clamp(radius * 0.65, 320.0, 2400.0);
    float medium = 1.0 - smoothstep(reach * 0.25, reach, distance);
    float close = 1.0 - smoothstep(48.0, min(384.0, reach * 0.65), distance);
    if (medium <= 0.0 && close <= 0.0) return;
    // Fixed metre/block scales: detail never stretches or swims when a tile refines or a face changes.
    vec4 texture = vec4(0);
    float weight = medium * cdFilter(footprint, 48.0);
    if (weight > 0.0) texture += cdNoise(p / 48.0) * weight * vec4(0.42, vec3(0.10));
    weight = medium * cdFilter(footprint, 12.0);
    if (weight > 0.0) texture += cdNoise(p / 12.0 + 19.7) * weight * vec4(0.24, vec3(0.08));
    weight = close * cdFilter(footprint, 2.0);
    if (weight > 0.0) texture += cdNoise(p / 2.0 + 43.1) * weight * vec4(0.22, vec3(0.10));
    weight = close * cdFilter(footprint, 0.25);
    if (weight > 0.0) texture += cdNoise(p * 4.0 + 71.3) * weight * vec4(0.12, vec3(0.04));
    // Keep the surveyed material/biome color. Water gets restrained surface variation, never rocky relief.
    albedo = clamp(albedo * (1.0 + texture.x * mix(0.08, 1.0, land)), 0.0, 1.0);
    vec3 gradient = texture.yzw - normal * dot(normal, texture.yzw);
    normal = normalize(normal - gradient * land);
}
#endif
