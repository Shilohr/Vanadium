#ifndef VANADIUM_SOLAR_SHAPE
#define VANADIUM_SOLAR_SHAPE
// Shared by native rendering, Photon's visible/reflected skies, and GPU eclipse coverage.
// Matches SolarShape: half-width one, 8% edge rounding, fixed heliocentric orientation.
const float cpSolarRounding = 0.08;
const float cpSolarCore = 1.0 - cpSolarRounding;
vec4 cpSolarIntersection(vec3 o, vec3 d) {
    vec3 inv = 1.0 / mix(vec3(1e-9), d, greaterThan(abs(d), vec3(1e-9)));
    vec3 a = (-vec3(1) - o) * inv, b = (vec3(1) - o) * inv;
    vec3 lo = min(a, b), hi = max(a, b);
    float t = max(0.0, max(lo.x, max(lo.y, lo.z)));
    float end = min(hi.x, min(hi.y, hi.z));
    for (int i = 0; i < 48 && t <= end; ++i) {
        vec3 p = o + t * d;
        vec3 q = abs(p) - cpSolarCore;
        float gap = length(max(q, 0.0)) + min(max(q.x, max(q.y, q.z)), 0.0) - cpSolarRounding;
        if (gap < 0.00001) return vec4(p, t);
        t += gap;
    }
    return vec4(0, 0, 0, -1);
}
vec4 cpSolarSurface(vec3 o, vec3 d) {
    vec4 hit = cpSolarIntersection(o, d);
    if (hit.w < 0.0) return vec4(0);
    vec3 n = normalize(hit.xyz - clamp(hit.xyz, -cpSolarCore, cpSolarCore));
    // Emissive on every face. Warm facet contrast keeps the cube legible through bloom.
    float facet = dot(abs(n), normalize(vec3(0.3, 0.9, 0.2)));
    facet = 0.12 + 0.88 * facet * facet;
    vec3 tint = mix(vec3(1.0, 0.55, 0.21), vec3(1.0, 0.97, 0.86), facet);
    return vec4(tint * facet, 1.0);
}
vec4 cpSolarImage(vec3 o, vec3 d, vec3 dx, vec3 dy) {
    // Caller evaluates derivatives before hit/miss branches. Also safe to include in vertex/compute stages.
    return 0.25 * (cpSolarSurface(o, normalize(d - dx - dy)) + cpSolarSurface(o, normalize(d + dx - dy))
        + cpSolarSurface(o, normalize(d - dx + dy)) + cpSolarSurface(o, normalize(d + dx + dy)));
}
float cpSolarSolidAngle(vec3 o) {
    vec3 view = normalize(o);
    // Projected rounded-box area: box zonotope + perimeter*rounding + circular corners.
    float area = 4.0 * cpSolarCore * cpSolarCore * dot(abs(view), vec3(1));
    float perimeter = 4.0 * cpSolarCore * dot(sqrt(max(vec3(0), 1.0 - view * view)), vec3(1));
    return max((area + perimeter * cpSolarRounding + 3.14159265 * cpSolarRounding * cpSolarRounding) / dot(o, o), 1e-6);
}
#endif
