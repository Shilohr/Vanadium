// Photon coefficients and phase functions, integrated over the finite planetary atmosphere.
// Six molecular scale heights span the shell. Aerosols fall off much faster; the ozone profile
// occupies the clear air above the weather. Optical-depth units preserve the vertical air column
// as the atmosphere's geometric height changes. The upper boundary is independent of cloud heights.
float cpAirUnits() { return 50400.0 / max(0.001, cpPlanetShape.z); }
vec3 cpAirDensity(vec3 p) {
    if (cpPlanetShape.z <= 0.0) return vec3(0);
    float h = max(0.0, cpAltitude(p));
    float fade = 1.0 - smoothstep(0.75 * cpPlanetShape.z, cpPlanetShape.z, h);
    return atmosphere_density(planet_radius + h * cpAirUnits()) * fade;
}
vec3 cpSunTransmission(vec3 p) {
    float visibility = cpSunVisibility(p);
    if (visibility <= 0.0) return vec3(0);
    // Samples outside the rounded shell have zero density; the analytic AABB avoids nested SDF marches.
    vec2 hit = cpBounds(p, cpSunPlanet, cpPlanetShape.x + cpPlanetShape.z);
    if (hit.y <= 0.0) return vec3(visibility);
    float stepLength = (hit.y - hit.x) / 6.0;
    vec3 mass = vec3(0);
    for (int i = 0; i < 6; ++i) mass += cpAirDensity(p + cpSunPlanet * (hit.x + (float(i) + 0.5) * stepLength));
    return visibility * exp(-air_extinction_coefficients * mass * (stepLength * cpAirUnits()));
}
mat2x3 cpAir(vec3 o, vec3 d, float limit, float dither) {
    if (cpPlanetShape.z <= 0.0) return mat2x3(vec3(0), vec3(1));
    vec2 hit = cpInterval(o, d, cpPlanetShape.x - cpPlanetShape.y, cpPlanetShape.y + cpPlanetShape.z);
    hit.y = min(hit.y, limit);
    if (hit.y <= hit.x) return mat2x3(vec3(0), vec3(1));
    const int steps = 20;
    float ds = (hit.y - hit.x) / float(steps);
    float nu = dot(d, cpSunPlanet);
    float rayleighPhase = 3.0 / (16.0 * pi) * (1.0 + nu * nu);
    vec3 miePhase = atmosphere_mie_phase_sun(nu);
    vec3 sum = vec3(0), trans = vec3(1);
    for (int i = 0; i < steps; ++i) {
        vec3 p = o + d * (hit.x + (float(i) + dither) * ds);
        vec3 density = cpAirDensity(p);
        vec3 extinction = air_extinction_coefficients * density;
        vec3 stepTrans = exp(-extinction * (ds * cpAirUnits()));
        vec3 integral = (1.0 - stepTrans) / max(extinction, vec3(1e-10));
        vec3 direct = cpSunTransmission(p) * sunlight_color * (7.0 * SUN_I);
        float day = smoothstep(-0.2, 0.25, dot(cpNormal(p), cpSunPlanet));
        vec3 ambient = vec3(0.06, 0.09, 0.16) * day + vec3(0.0003, 0.0005, 0.001);
        ambient += vec3(0.008, 0.012, 0.022) * cpPlanetMoonLight * max(0.0, dot(cpNormal(p), cpMoonDirection(p)));
        vec3 source = air_rayleigh_coefficient * density.x * (direct * rayleighPhase + ambient)
            + air_mie_coefficient * (air_mie_albedo * density.y) * (direct * miePhase + ambient);
        sum += trans * integral * source;
        trans *= stepTrans;
    }
    return mat2x3(max(sum, vec3(0)), clamp(trans, 0.0, 1.0));
}
mat2x3 cpSceneAir(vec3 sceneOrigin, vec3 sceneDir, float limit) {
    vec3 o = (cpPlanetFromScene * vec4(sceneOrigin, 1)).xyz;
    vec3 d = normalize(mat3(cpPlanetFromScene) * sceneDir);
    return cpAir(o, d, cpOpaqueStop(o, d, limit), 0.5);
}
