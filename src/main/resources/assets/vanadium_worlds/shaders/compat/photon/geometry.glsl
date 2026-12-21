// Inserted by the Photon v1.4 adapter after global.glsl. All lengths here are blocks.
#ifndef VANADIUM_PHOTON_GEOMETRY
#define VANADIUM_PHOTON_GEOMETRY
uniform int cpActive;
uniform int cpAirless;
uniform int cpHistoryValid;
uniform int cpMediumChanged;
uniform mat4 cpPlanetFromScene;
uniform mat4 cpMoonFromScene;
uniform mat4 cpMoonFromPlanet;
uniform int cpExtraCount;
uniform mat4 cpExtraPose[16];
uniform vec2 cpExtraShape[16];
uniform vec3 cpExtraColor[16];
uniform vec3 cpMoonAlbedo;
uniform mat4 cpPreviousClipFromPlanet;
uniform mat3 cpStarsFromScene;
uniform mat3 cpSceneFromView;
uniform mat3 vanadium_faceTurn;
uniform vec3 cpPlanetShape; // radius, rounding, atmospheric height
uniform float cpWeatherHeight;
uniform vec2 cpMoonShape;
uniform vec3 cpSunPlanet;
uniform vec3 cpLightScene;
uniform vec3 cpSurfaceUp;
uniform float cpLightIsSun;
uniform float cpTime;
uniform float cpDeltaTime;
uniform float cpWeatherDelta;
uniform float cpRain;
uniform float cpThunder;
uniform float cpPhase;
uniform float cpPlanetMoonLight;
uniform float cpMoonSolarVisibility;
uniform float cpMoonGlow;
uniform float cpSolarVisibility;
uniform float cpSunAngularRadius;
uniform vec3 cpSunOrigin;
uniform float cpSunRadius;
uniform mat3 cpSunFromPlanet;
uniform mat4 cpSolarSamples0;
uniform mat4 cpSolarSamples1;
uniform mat4 cpSolarSamples2;
uniform mat4 cpSolarSamples3;
uniform sampler2D vanadium_planetTex;
uniform sampler2D cpMoonDepth;
uniform sampler2D cpBlockCloudTex;
const float cpFar = 1e12;
// VANADIUM_SURFACE_INCLUDE

float cpSdf(vec3 p, float core, float rounding) {
    vec3 q = abs(p) - core;
    return length(max(q, 0.0)) + min(max(q.x, max(q.y, q.z)), 0.0) - rounding;
}
float cpAltitude(vec3 p) {
    return cpSdf(p, cpPlanetShape.x - cpPlanetShape.y, cpPlanetShape.y);
}
vec3 cpNormal(vec3 p) {
    vec3 n = p - clamp(p, -cpPlanetShape.x + cpPlanetShape.y, cpPlanetShape.x - cpPlanetShape.y);
    return dot(n, n) > 1e-8 ? normalize(n) : vec3(0, 1, 0);
}
vec3 cpMoonDirection(vec3 p) {
    vec3 center = -transpose(mat3(cpMoonFromPlanet)) * cpMoonFromPlanet[3].xyz;
    return normalize(center - p);
}
vec3 cpWeights(vec3 p) {
    vec3 w = pow(abs(cpNormal(p)), vec3(4.0));
    return w / max(dot(w, vec3(1)), 1e-6);
}
vec2 cpBounds(vec3 o, vec3 d, float radius) {
    vec3 inv = 1.0 / mix(vec3(1e-9), d, greaterThan(abs(d), vec3(1e-9)));
    vec3 a = (-radius - o) * inv, b = (radius - o) * inv;
    return vec2(max(0.0, max_of(min(a, b))), min_of(max(a, b)));
}
// The rounded box is convex. March inward from both ends of its AABB to obtain the complete chord.
vec2 cpInterval(vec3 o, vec3 d, float core, float rounding) {
    vec2 t = cpBounds(o, d, core + rounding);
    if (t.y <= t.x) return vec2(-1);
    float tolerance = max(0.005, (core + rounding) * 1e-6);
    bool hit = false;
    for (int i = 0; i < 64; ++i) {
        float gap = cpSdf(o + d * t.x, core, rounding);
        if (gap < tolerance) { hit = true; break; }
        t.x += gap;
        if (t.x >= t.y) return vec2(-1);
    }
    if (!hit) return vec2(-1);
    for (int i = 0; i < 64; ++i) {
        float gap = cpSdf(o + d * t.y, core, rounding);
        if (gap < tolerance) break;
        t.y -= gap;
        if (t.y <= t.x) return vec2(-1);
    }
    return t;
}
float cpPlanetHit(vec3 o, vec3 d, float limit) {
    float highest = max(0.0, csMaximum() - cpPlanetShape.x);
    // Loaded chunks supply nearby relief. A distant column proxy must not close a cave or hide nearby clouds.
    bool local = cpAirless == 0 && cpAltitude(o) < highest + 8.0;
    if (local) {
        vec2 t = cpInterval(o, d, cpPlanetShape.x - cpPlanetShape.y, max(0.01, cpPlanetShape.y + min(-2.0, cpAltitude(o) - 2.0)));
        return t.y > 0.0 ? min(limit, t.x) : limit;
    }
    return csHit(o, d, limit);
}
float cpLunarHeight(vec3 p) {
    vec3 n = normalize(p);
    vec2 uv = vec2(atan(n.z, n.x) / tau + 0.5, asin(clamp(n.y, -1.0, 1.0)) / pi + 0.5);
    ivec2 cell = clamp(ivec2(uv * vec2(256, 128)), ivec2(0), ivec2(255, 127));
    vec2 rg = floor(texelFetch(cpMoonDepth, cell, 0).rg * 255.0 + 0.5);
    return (rg.x + 256.0 * rg.y - 32768.0) / 256.0;
}
float cpLunarHit(vec3 planetOrigin, vec3 planetDir, float limit) {
    vec3 o = (cpMoonFromPlanet * vec4(planetOrigin, 1)).xyz;
    vec3 d = mat3(cpMoonFromPlanet) * planetDir;
    float highest = min(12.0, cpMoonShape.x * 0.06);
    vec2 bound = cpBounds(o, d, cpMoonShape.x + highest);
    if (bound.y <= bound.x || bound.x >= limit) return limit;
    float t = bound.x;
    bool local = cpAirless != 0 && cpSdf(o, cpMoonShape.x - cpMoonShape.y, cpMoonShape.y) < highest + 8.0;
    for (int i = 0; i < 128; ++i) {
        vec3 p = o + t * d;
        float h = cpSdf(p, cpMoonShape.x - cpMoonShape.y, cpMoonShape.y);
        float terrain = local ? min(-16.0, cpSdf(o, cpMoonShape.x - cpMoonShape.y, cpMoonShape.y) - 2.0) : cpLunarHeight(p);
        if (h <= terrain) return t;
        t += max(h - highest, max(0.2, cpMoonShape.x / 128.0));
        if (t >= min(limit, bound.y)) break;
    }
    return limit;
}
float cpOpaqueStop(vec3 planetOrigin, vec3 planetDir, float limit) {
    float stop = cpLunarHit(planetOrigin, planetDir, cpPlanetHit(planetOrigin, planetDir, limit));
    for (int i = 0; i < cpExtraCount; ++i) {
        vec3 o = (cpExtraPose[i] * vec4(planetOrigin, 1)).xyz;
        vec3 d = mat3(cpExtraPose[i]) * planetDir;
        vec2 hit = cpInterval(o, d, cpExtraShape[i].x - cpExtraShape[i].y, cpExtraShape[i].y);
        if (hit.y > 0.0) stop = min(stop, hit.x);
    }
    return stop;
}
float cpSolarRayVisible(vec3 o, vec3 d, float core, float rounding) {
    vec2 hit = cpBounds(o, d, core + rounding);
    if (hit.y <= hit.x) return 1.0;
    float t = hit.x;
    for (int i = 0; i < 48; ++i) {
        float gap = cpSdf(o + t * d, core, rounding);
        if (gap < 0.01) return 0.0;
        t += gap;
        if (t >= hit.y) break;
    }
    return 1.0;
}
vec3 cpSolarPoint(int i) {
    if (i < 4) return cpSolarSamples0[i].xyz;
    if (i < 8) return cpSolarSamples1[i - 4].xyz;
    if (i < 12) return cpSolarSamples2[i - 8].xyz;
    return cpSolarSamples3[i - 12].xyz;
}
// Limit the shortcut to deferred shading. The sky map and clouds share this include.
#if defined PROGRAM_DEFERRED4
bool cpFaceBlocksSun(vec3 o, vec3 normal, float core, float rounding, vec3 solarOrigin, mat3 solarFromBody) {
    // Start over one flat face. Keep the entry calculation within the marcher's 0.01-block tolerance.
    vec3 a = abs(o);
    float second = max_of(min(a, a.yzx));
    float height = max_of(a) - (core + rounding);
    if (second >= core - 1.0 || height <= 0.0 || height >= 2048.0 || max_of(a) >= 65536.0) return false;

    // Before normalization every emitter ray is -center plus a rotated point in the unit cube.
    // Bound its radius (sqrt(3) < 2) with slack for the transform, even at large solar distances.
    vec3 center = transpose(solarFromBody) * solarOrigin;
    float distanceToSun = length(solarOrigin);
    float pad = 2.0 + 0.0001 * distanceToSun;
    float inward = dot(normal, center) - pad;
    if (inward <= 0.01 * distanceToSun) return false;

    // When even the slowest ray reaches two blocks inside the core, the whole bundle must fit
    // with a block to spare. Both transverse coordinates then stay on the flat face by convexity.
    float reach = (height + rounding + 2.0) / inward;
    return max_of(abs(o - center * reach)) + pad * reach < core - 1.0;
}
#endif
float cpDiscVisibility(vec3 o, vec3 d, float core, float rounding, vec3 solarOrigin, mat3 solarFromBody) {
    // Most air/cloud samples are well outside the penumbra. Bound the whole solar cone first.
    float bound = sqrt(3.0) * core + rounding;
    float t = -dot(o, d);
    float spread = tan(cpSunAngularRadius);
    if (t < -bound) return 1.0;
    float side = length(cross(o, d));
    float beam = max(0.0, t) * spread;
    if (side > bound / cos(cpSunAngularRadius) + beam) return 1.0;
    if (t > 0.0 && side + beam < (core + rounding) * 0.99) return 0.0;
    vec3 normal = normalize(o - clamp(o, -core, core));
    if (dot(normal, d) > sin(cpSunAngularRadius)) return 1.0;
#if defined PROGRAM_DEFERRED4
    if (cpFaceBlocksSun(o, normal, core, rounding, solarOrigin, solarFromBody)) return 0.0;
#endif
    float visible = 0.0;
    // The frame snapshot supplies equal-area points on the actual cubic emitter.
    // No repeated emitter raymarch inside every atmospheric/cloud lighting sample.
    for (int i = 0; i < 16; ++i) {
        vec3 ray = transpose(solarFromBody) * normalize(cpSolarPoint(i) - solarOrigin);
        visible += cpSolarRayVisible(o + ray * 0.1, ray, core, rounding);
    }
    return visible / 16.0;
}
float cpSunVisibility(vec3 p) {
    vec3 solarOrigin = cpSunOrigin + cpSunFromPlanet * (p - cpPlanetFromScene[3].xyz) / cpSunRadius;
    float planet = cpDiscVisibility(p, cpSunPlanet, cpPlanetShape.x - cpPlanetShape.y, cpPlanetShape.y, solarOrigin, cpSunFromPlanet);
    if (planet <= 0.0) return 0.0;
    vec3 o = (cpMoonFromPlanet * vec4(p, 1)).xyz;
    vec3 d = mat3(cpMoonFromPlanet) * cpSunPlanet;
    float visible = planet * cpDiscVisibility(o, d, cpMoonShape.x - cpMoonShape.y, cpMoonShape.y,
        solarOrigin, cpSunFromPlanet * transpose(mat3(cpMoonFromPlanet)));
    for (int i = 0; i < cpExtraCount && visible > 0.0; ++i) {
        vec3 eo = (cpExtraPose[i] * vec4(p, 1)).xyz;
        vec3 ed = mat3(cpExtraPose[i]) * cpSunPlanet;
        visible *= cpDiscVisibility(eo, ed, cpExtraShape[i].x - cpExtraShape[i].y, cpExtraShape[i].y,
            solarOrigin, cpSunFromPlanet * transpose(mat3(cpExtraPose[i])));
    }
    return visible;
}
float cpCloudBase() { return min(128.0, 0.4 * cpWeatherHeight); }
float cpNoctilucentBottom() { return 0.82 * cpPlanetShape.z; }
float cpNoctilucentTop() { return 0.84 * cpPlanetShape.z; }
float cpCloudUnits() {
    float top = max(CLOUDS_CUMULUS_ALTITUDE * (1.0 + CLOUDS_CUMULUS_THICKNESS),
        max(CLOUDS_ALTOCUMULUS_ALTITUDE * (1.0 + CLOUDS_ALTOCUMULUS_THICKNESS),
            CLOUDS_CIRRUS_ALTITUDE + CLOUDS_CIRRUS_THICKNESS));
    return max(CLOUDS_SCALE, top / (0.8 * cpWeatherHeight - cpCloudBase()));
}
float cpCloudAltitude(vec3 p) { return (cpAltitude(p) - cpCloudBase()) * cpCloudUnits(); }
float cpCongestusUnits() {
    return max(cpCloudUnits(), CLOUDS_CUMULUS_CONGESTUS_ALTITUDE * (1.0 + CLOUDS_CUMULUS_CONGESTUS_THICKNESS)
        / (0.8 * cpWeatherHeight - cpCloudBase()));
}
float cpBlockUnits() {
    return max(1.0, (max(BLOCKY_CLOUDS_ALTITUDE, BLOCKY_CLOUDS_ALTITUDE_2) + BLOCKY_CLOUDS_THICKNESS)
        / (0.8 * cpWeatherHeight - cpCloudBase()));
}
float cpNoiseScale() { return clamp(2000.0 / cpPlanetShape.x, CLOUDS_SCALE, 40.0); }
vec4 cpNoise(sampler2D tex, vec3 p, vec3 w, float frequency, vec2 offset) {
    return texture(tex, p.yz * frequency + offset) * w.x
        + texture(tex, p.xz * frequency + offset) * w.y
        + texture(tex, p.xy * frequency + offset) * w.z;
}
#endif
