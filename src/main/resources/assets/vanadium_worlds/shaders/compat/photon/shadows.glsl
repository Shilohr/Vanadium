    if (cpActive != 0) {
        if (cpAirless != 0) return vec2(1);
        vec3 p = (cpPlanetFromScene * vec4(unproject_cloud_shadow_map(uv), 1)).xyz;
        vec3 d = normalize(mat3(cpPlanetFromScene) * cpLightScene);
        // Anchor at the sunward surface, independent of the shadow camera's depth plane.
        // Starting at that plane loses shadows when the viewer climbs above the clouds.
        p -= d * (dot(p, d) + 2.0 * (cpPlanetShape.x + cpPlanetShape.z));
        vec2 body = cpInterval(p, d, cpPlanetShape.x - cpPlanetShape.y, cpPlanetShape.y);
        if (body.y > body.x) p += d * (body.y + 0.01);
        vec2 bands[10];
        int count = cpCloudBands(p, d, cpFar, bands);
        float optical = 0.0;
        for (int band = 0; band < count; ++band) {
            float ds = (bands[band].y - bands[band].x) / 4.0;
            for (int i = 0; i < 4; ++i) {
                vec3 samplePoint = p + d * (bands[band].x + (float(i) + 0.5) * ds);
                optical += cpCloudMedium(samplePoint, max(cwFootprint(samplePoint), ds * 0.5)).x * ds;
            }
        }
        return vec2(exp(-optical));
    }
