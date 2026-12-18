// One normalized area emitter for both the visible sky and off-screen reflections.
vec3 cpSolarCube(vec3 d) {
    vec3 ray = cpSunFromPlanet * d;
    vec4 solar = cpSolarImage(cpSunOrigin, ray, 0.25 * dFdx(ray), 0.25 * dFdy(ray));
    // A restrained surface radiance keeps the warm facets visible while Photon supplies soft bloom.
    return sunlight_color * (7.0 * SUN_I * 0.035 / cpSolarSolidAngle(cpSunOrigin)) * solar.rgb;
}

// Off-screen sky reflections use the same body relief, colors and illumination as the visible sky.
vec3 cpReflectionBackground(vec3 o, vec3 d, float stop) {
    vec3 solar = cpSolarCube(d);
    if (stop >= cpFar * 0.5) {
        return solar;
    }
    vec3 p = o + d * stop;
    for (int i = 0; i < cpExtraCount; ++i) {
        vec3 ep = (cpExtraPose[i] * vec4(p, 1)).xyz;
        float core = cpExtraShape[i].x - cpExtraShape[i].y;
        if (cpSdf(ep, core, cpExtraShape[i].y) < 0.1) {
            vec3 normal = normalize(ep - clamp(ep, -core, core));
            vec3 sun = mat3(cpExtraPose[i]) * cpSunPlanet;
            float day = smoothstep(-0.02, 0.15, dot(normal, sun));
            return pow(cpExtraColor[i], vec3(2.2)) * rec709_to_working_color * mix(vec3(0.012, 0.015, 0.022), vec3(1), day);
        }
    }
    vec3 lunar = (cpMoonFromPlanet * vec4(p, 1)).xyz;
    bool moon = cpSdf(lunar, cpMoonShape.x - cpMoonShape.y, cpMoonShape.y) < min(12.0, cpMoonShape.x * 0.06) + 1.0;
    vec3 normal = moon ? normalize(lunar - clamp(lunar, -cpMoonShape.x + cpMoonShape.y, cpMoonShape.x - cpMoonShape.y)) : cpNormal(p);
    vec3 reliefNormal = moon ? normal : csNormal(p);
    vec3 sun = moon ? mat3(cpMoonFromPlanet) * cpSunPlanet : cpSunPlanet;
    vec3 albedo = moon ? cpMoonAlbedo * (clamp(155.0 + cpLunarHeight(lunar) * 4.0, 100.0, 190.0) / 155.0)
        : csColor(p);
    float footprint = max(length(dFdx(p)), length(dFdy(p)));
    cdSurface(albedo, reliefNormal, moon ? lunar : p, moon ? 1.0 : csLand(p),
        moon ? cpMoonShape.x : cpPlanetShape.x, stop, footprint);
    float day = smoothstep(-0.02, 0.15, dot(normal, sun));
    float illumination = moon ? cpMoonSolarVisibility : cpSunVisibility(p + normal);
    if (moon) {
        // Match the core lunar mesh's radiance, including its night side and eclipse.
        day *= 0.4 + 0.6 * max(0.0, dot(reliefNormal, sun));
        return albedo * (mix(vec3(0.012, 0.015, 0.022), vec3(max(0.001, illumination)), day)
            + vec3(0.8, 0.9, 1.0) * day * illumination * cpMoonGlow);
    }
    return pow(albedo, vec3(2.2)) * rec709_to_working_color
        * mix(vec3(0.012, 0.015, 0.022), vec3(illumination * (0.4 + 0.6 * max(0.0, dot(reliefNormal, sun)))), day);
}
