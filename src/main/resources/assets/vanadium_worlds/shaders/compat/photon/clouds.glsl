// Photon's scattering over a server-owned regional weather field.
vec2 cpRegionalMedium(vec3 p, float footprint) {
    float h = cpAltitude(p) / cpWeatherHeight;
    if (h < 0.30 || h > 0.79) return vec2(0);
    vec4 cover = cwWeather(p, 0);
    vec4 weather = cwWeather(p, 1);
    float density = 0.0;
#ifdef CLOUDS_CUMULUS
    float base = 0.33 + 0.10 * (1.0 - weather.y);
    vec3 column = cwDetail(cwFoot(p), 0.0) * cpNoiseScale();
    float topShape = cwNoise(column * 0.005) * 0.75 + cwNoise(column * 0.017) * 0.25;
    float thickness = min(0.78 - base, (0.08 + 0.24 * weather.x + 0.08 * weather.z) * (0.55 + topShape));
    float v = (h - base) / thickness;
    if (v > 0.0 && v < 1.0 && cover.x > 0.01) {
        vec3 field = cwDetail(p, 0.0) * cpNoiseScale();
        float billows = cwNoise(field * 0.005);
        float erosion = cwNoise(field * 0.02);
        float shape = cover.x - 0.30 - 0.50 * billows - 0.14 * erosion;
        // Saturated rain cores retain a continuous deck; fair-weather cumulus keeps gaps between billows.
        if (cover.w > 0.0) shape = max(shape, cover.w * (0.10 + 0.18 * billows));
        shape -= smoothstep(0.25, 1.0, v) * (0.22 - 0.12 * weather.x);
        shape = cwCloudDetail(field / cpNoiseScale(), shape, length(p - cwCamera), footprint);
        density += max(shape, 0.0) * smoothstep(0.0, 0.12, v) * (1.0 - smoothstep(0.75, 1.0, v))
            * (0.11 + 0.10 * cover.w) * CLOUDS_CUMULUS_DENSITY;
    }
#endif
#ifdef CLOUDS_ALTOCUMULUS
    if (h > 0.61 && h < 0.67 && cover.y > 0.01) {
        vec3 field = cwDetail(p, 1.0) * cpNoiseScale();
        float billows = cwNoise(field * 0.012);
        float v = (h - 0.61) / 0.06;
        float shape = cwCloudDetail(field / cpNoiseScale(), cover.y - 0.30 - billows * 0.42, length(p - cwCamera), footprint);
        density += max(0.0, shape) * (4.0 * v * (1.0 - v))
            * 0.07 * CLOUDS_ALTOCUMULUS_DENSITY;
    }
#endif
#ifdef CLOUDS_CIRRUS
    if (h > 0.72 && h < 0.76 && cover.z > 0.01) {
        vec3 field = cwDetail(p, 2.0) * cpNoiseScale();
        // Elongated high-altitude ice wisps. Coordinates stay three-dimensional at cube corners.
        field += cwAxis * dot(field, cwAxis) * 3.0;
        float wisps = cwNoise(field * 0.009);
        float v = (h - 0.72) / 0.04;
        float shape = cwCloudDetail(field / cpNoiseScale(), cover.z - 0.25 - wisps * 0.35, length(p - cwCamera), footprint);
        density += max(0.0, shape) * (4.0 * v * (1.0 - v)) * 0.018 * CLOUDS_CIRRUS_DENSITY;
    }
#endif
    // Optical thickness remains comparable on small and large atmospheres.
    density *= 256.0 / cpWeatherHeight;
    return density * vec2(1.0, 1.0 - cover.w * 0.12);
}

float cpCirrusDensity(vec3 p) {
    float altitude = cpCloudAltitude(p);
    // Photon's cirrus is a planar sheet. Give it finite thickness without extruding its fine wisps into columns.
    float h = (altitude - CLOUDS_CIRRUS_ALTITUDE) / (0.1 * CLOUDS_CIRRUS_THICKNESS);
    if (h <= 0.0 || h >= 1.0) return 0.0;
    vec3 w = cpWeights(p);
    p *= cpNoiseScale();
    return 10.0 * (clouds_cirrus_density(p.yz, h) * w.x + clouds_cirrus_density(p.xz, h) * w.y
        + clouds_cirrus_density(p.xy, h) * w.z);
}
float cpNoctilucent(vec3 p) {
#if defined CLOUDS_NOCTILUCENT && !defined BLOCKY_CLOUDS
    if (clouds_params.noctilucent_amount < 0.001) return 0.0;
    float thickness = cpNoctilucentTop() - cpNoctilucentBottom();
    float h = (cpAltitude(p) - cpNoctilucentBottom()) / thickness;
    if (h <= 0.0 || h >= 1.0) return 0.0;
    vec3 w = cpWeights(p), field = p * cpNoiseScale();
    float density = clouds_noctilucent_density(field.yz, vec3(0)) * w.x
        + clouds_noctilucent_density(field.xz, vec3(0)) * w.y
        + clouds_noctilucent_density(field.xy, vec3(0)) * w.z;
    return density * (6.0 * h * (1.0 - h)) / thickness;
#else
    return 0.0;
#endif
}
vec2 cpCloudMedium(vec3 p, float footprint) {
    vec2 medium = vec2(0);
#ifdef BLOCKY_CLOUDS
    float altitude = (cpAltitude(p) - cpCloudBase()) * cpBlockUnits();
    vec3 w = cpWeights(p);
    vec3 field = p * cpNoiseScale() / CLOUDS_SCALE;
    for (int layer = 0; layer < 2; ++layer) {
#ifndef BLOCKY_CLOUDS_LAYER_2
        if (layer == 1) break;
#endif
        float bottom = layer == 0 ? BLOCKY_CLOUDS_ALTITUDE : BLOCKY_CLOUDS_ALTITUDE_2;
        float h = (altitude - bottom) / BLOCKY_CLOUDS_THICKNESS;
        if (h <= 0.0 || h >= 1.0) continue;
        float offset = layer == 0 ? 0.0 : 3000.0;
        float density = blocky_clouds_density(field.yxz, h, offset) * w.x
            + blocky_clouds_density(field, h, offset) * w.y
            + blocky_clouds_density(field.xzy, h, offset) * w.z;
        if (cwActive != 0) {
            vec4 weather = cwWeather(p, 0);
            density = max(density * smoothstep(0.15, 0.8, weather.x), weather.w * 0.15);
        }
        medium += density * cpBlockUnits() * vec2(1, BLOCKY_CLOUDS_BRIGHTNESS);
    }
    return medium;
#else
    if (cwActive != 0) return cpRegionalMedium(p, footprint) + vec2(cpNoctilucent(p) * 0.001);
#ifdef CLOUDS_CUMULUS
    float cu = clouds_cumulus_density(p);
    medium += cu * vec2(clouds_params.l0_extinction_coeff, clouds_params.l0_scattering_coeff);
#endif
#ifdef CLOUDS_ALTOCUMULUS
    float ac = clouds_altocumulus_density(p) * (0.1 * CLOUDS_ALTOCUMULUS_DENSITY);
    medium += ac * vec2(1.0, 1.0 - 0.33 * cpRain);
#endif
#ifdef CLOUDS_CIRRUS
    medium += cpCirrusDensity(p) * vec2(clouds_cirrus_extinction_coeff, clouds_cirrus_scattering_coeff);
#endif
    medium *= cpCloudUnits();
#ifdef CLOUDS_CUMULUS_CONGESTUS
    if (clouds_params.cumulus_congestus_blend > 0.001) {
        medium += clouds_cumulus_congestus_density(p) * cpCongestusUnits()
            * vec2(0.08, 0.08 * (1.0 - 0.2 * cpRain)) * CLOUDS_CUMULUS_CONGESTUS_DENSITY;
    }
#endif
    return medium + vec2(cpNoctilucent(p) * 0.001);
#endif
}
vec2 cpCloudMedium(vec3 p) { return cpCloudMedium(p, cwFootprint(p)); }
// A shell can contribute a near and a far interval; both are required at the planetary limb.
void cpAddBand(vec3 o, vec3 d, float bottom, float top, float stop, inout vec2 bands[10], inout int count) {
    float core = cpPlanetShape.x - cpPlanetShape.y;
    vec2 outer = cpInterval(o, d, core, cpPlanetShape.y + cpCloudBase() + top / cpCloudUnits());
    outer.y = min(outer.y, stop);
    if (outer.y <= outer.x) return;
    vec2 inner = cpInterval(o, d, core, cpPlanetShape.y + cpCloudBase() + bottom / cpCloudUnits());
    if (inner.y <= outer.x || inner.x >= outer.y || inner.y < 0.0) bands[count++] = outer;
    else {
        if (inner.x > outer.x) bands[count++] = vec2(outer.x, min(inner.x, outer.y));
        if (inner.y < outer.y) bands[count++] = vec2(max(outer.x, inner.y), outer.y);
    }
}
float cpCloudOpticalDepth(vec3 p, vec3 light, float initialStep) {
    float optical = 0.0, t = 0.0, ds = initialStep;
    for (int i = 0; i < CLOUDS_CUMULUS_LIGHTING_STEPS; ++i) {
        vec3 samplePoint = p + light * (t + ds * 0.5);
        optical += cpCloudMedium(samplePoint, max(cwFootprint(samplePoint), ds * 0.5)).x * ds;
        t += ds;
        ds *= 2.0;
    }
    return optical;
}
int cpCloudBands(vec3 o, vec3 d, float stop, out vec2 bands[10]) {
    for (int i = 0; i < 10; ++i) bands[i] = vec2(0);
    int count = 0;
#ifdef BLOCKY_CLOUDS
    cpAddBand(o, d, BLOCKY_CLOUDS_ALTITUDE * cpCloudUnits() / cpBlockUnits(),
        (BLOCKY_CLOUDS_ALTITUDE + BLOCKY_CLOUDS_THICKNESS) * cpCloudUnits() / cpBlockUnits(), stop, bands, count);
#ifdef BLOCKY_CLOUDS_LAYER_2
    cpAddBand(o, d, BLOCKY_CLOUDS_ALTITUDE_2 * cpCloudUnits() / cpBlockUnits(),
        (BLOCKY_CLOUDS_ALTITUDE_2 + BLOCKY_CLOUDS_THICKNESS) * cpCloudUnits() / cpBlockUnits(), stop, bands, count);
#endif
#else
    if (cwActive != 0) {
#ifdef CLOUDS_CUMULUS
        cpAddBand(o, d, (0.30 * cpWeatherHeight - cpCloudBase()) * cpCloudUnits(),
            (0.79 * cpWeatherHeight - cpCloudBase()) * cpCloudUnits(), stop, bands, count);
#endif
#ifdef CLOUDS_ALTOCUMULUS
        cpAddBand(o, d, (0.61 * cpWeatherHeight - cpCloudBase()) * cpCloudUnits(),
            (0.67 * cpWeatherHeight - cpCloudBase()) * cpCloudUnits(), stop, bands, count);
#endif
#ifdef CLOUDS_CIRRUS
        cpAddBand(o, d, (0.72 * cpWeatherHeight - cpCloudBase()) * cpCloudUnits(),
            (0.76 * cpWeatherHeight - cpCloudBase()) * cpCloudUnits(), stop, bands, count);
#endif
    } else {
#ifdef CLOUDS_CUMULUS
    cpAddBand(o, d, CLOUDS_CUMULUS_ALTITUDE, CLOUDS_CUMULUS_ALTITUDE + clouds_cumulus_thickness, stop, bands, count);
#endif
#ifdef CLOUDS_ALTOCUMULUS
    cpAddBand(o, d, CLOUDS_ALTOCUMULUS_ALTITUDE, CLOUDS_ALTOCUMULUS_ALTITUDE + clouds_altocumulus_thickness, stop, bands, count);
#endif
#ifdef CLOUDS_CIRRUS
    cpAddBand(o, d, CLOUDS_CIRRUS_ALTITUDE, CLOUDS_CIRRUS_ALTITUDE + 0.1 * CLOUDS_CIRRUS_THICKNESS, stop, bands, count);
#endif
#ifdef CLOUDS_CUMULUS_CONGESTUS
    if (clouds_params.cumulus_congestus_blend > 0.001)
        cpAddBand(o, d, CLOUDS_CUMULUS_CONGESTUS_ALTITUDE * cpCloudUnits() / cpCongestusUnits(),
            (CLOUDS_CUMULUS_CONGESTUS_ALTITUDE + clouds_cumulus_congestus_thickness) * cpCloudUnits() / cpCongestusUnits(), stop, bands, count);
#endif
    }
#ifdef CLOUDS_NOCTILUCENT
    if (clouds_params.noctilucent_amount > 0.001)
        cpAddBand(o, d, (cpNoctilucentBottom() - cpCloudBase()) * cpCloudUnits(),
            (cpNoctilucentTop() - cpCloudBase()) * cpCloudUnits(), stop, bands, count);
#endif
#endif
    if (count == 0) return 0;
    for (int i = 1; i < count; ++i) {
        vec2 key = bands[i];
        int j = i - 1;
        while (j >= 0 && bands[j].x > key.x) { bands[j + 1] = bands[j]; --j; }
        bands[j + 1] = key;
    }
    // Merge overlapping layers, so user-selected heights cannot double-integrate cloud volume.
    int merged = 0;
    for (int i = 0; i < count; ++i) {
        if (merged > 0 && bands[i].x <= bands[merged - 1].y) bands[merged - 1].y = max(bands[merged - 1].y, bands[i].y);
        else bands[merged++] = bands[i];
    }
    return merged;
}
CloudsResult cpDrawClouds(vec3 sceneDir, float terrainDistance, float dither) {
    vec3 o = cpPlanetFromScene[3].xyz;
    vec3 d = normalize(mat3(cpPlanetFromScene) * sceneDir);
    float stop = cpOpaqueStop(o, d, terrainDistance < 0.0 ? cpFar : terrainDistance / CLOUDS_SCALE);
    vec2 bands[10];
    int merged = cpCloudBands(o, d, stop, bands);
    if (merged == 0) return clouds_not_hit;
    vec3 scattering = vec3(0);
    float trans = 1.0, weightedDistance = 0.0, weight = 0.0;
    float nu = dot(d, cpSunPlanet);
    for (int band = 0; band < merged; ++band) {
        vec2 span = bands[band];
        float slope = abs(dot(d, cpNormal(o + d * (span.x + span.y) * 0.5)));
        int steps = max(4, int(mix(float(CLOUDS_CUMULUS_PRIMARY_STEPS_H), float(CLOUDS_CUMULUS_PRIMARY_STEPS_Z), slope)));
        // Resolve nearby density without raising the whole planet's ray budget.
        if (cwActive != 0) {
            float close = 1.0 - smoothstep(64.0, 512.0, span.x);
            steps = max(steps, int(mix(float(steps), min(80.0, max(float(steps), (span.y - span.x) / 3.0)), close)));
        }
#ifdef PROGRAM_DEFERRED0
        steps = max(4, steps / 2);
#endif
        float ds = (span.y - span.x) / float(steps);
        for (int i = 0; i < steps; ++i) {
            float t = span.x + (float(i) + dither) * ds;
            vec3 p = o + d * t;
            vec2 medium = cpCloudMedium(p, max(cwFootprint(p), ds * 0.5));
            if (medium.x < 1e-6) continue;
            float stepTrans = exp(-medium.x * ds);
            vec3 up = cpNormal(p);
            float optical = cpCloudOpticalDepth(p, cpSunPlanet, max(0.1, clouds_cumulus_thickness / cpCloudUnits() * 0.02));
            float powder = clouds_powder_effect(medium.x / cpCloudUnits(), nu);
            float phase = clouds_phase_single(nu), light = 0.0, falloff = 1.0, extinction = 1.0;
            for (int order = 0; order < 4; ++order) {
                light += falloff * exp(-optical * extinction) * phase;
                falloff *= 0.55 * powder;
                extinction *= 0.4;
                phase = clouds_phase_multi(nu, pow(vec3(0.6, 0.9, 0.3), vec3(float(order + 2))));
            }
            vec3 sun = cpSunTransmission(p) * sunlight_color * (7.0 * SUN_I);
            float day = smoothstep(-0.15, 0.3, dot(up, cpSunPlanet));
            vec3 ambient = mix(vec3(0.002, 0.003, 0.006), vec3(0.22, 0.34, 0.55), day);
            ambient += vec3(0.04, 0.06, 0.10) * cpPlanetMoonLight * max(0.0, dot(up, cpMoonDirection(p)));
            vec3 color = (sun * light + ambient) * (medium.y / max(medium.x, 1e-6));
            float nlc = cpNoctilucent(p);
            if (nlc > 0.0) color += 0.35 * vec3(1.5, 2.0, 9.0) * nlc / max(medium.x, 1e-6)
                * henyey_greenstein_phase(nu, 0.8) * pulse(dot(up, cpSunPlanet), -0.10, 0.10) * cpSunVisibility(p);
            float contribution = trans * (1.0 - stepTrans);
            scattering += contribution * color;
            weightedDistance += contribution * t;
            weight += contribution;
            trans *= stepTrans;
            if (trans < 0.01) break;
        }
        if (trans < 0.01) break;
    }
    float distance = weight > 1e-6 ? weightedDistance / weight : 1e6;
    if (weight > 1e-6) {
        // Preserve the air in front of the cloud when the final pass composites over the full clear-sky integral.
        mat2x3 front = cpAir(o, d, distance, 0.5);
        scattering = scattering * front[1] + front[0] * (1.0 - trans);
    }
    // Match Photon's distance convention at the boundary; reprojection receives actual blocks.
    return CloudsResult(vec4(scattering, 0.0), trans, distance * CLOUDS_SCALE);
}
