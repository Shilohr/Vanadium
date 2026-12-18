    if (cpActive != 0) {
        vec3 v = screen_to_view_space(vec3(uv, 1.0), false, false);
        vec3 direction = normalize(mat3(gbufferModelViewInverse) * v);
        vec3 p = (cpPlanetFromScene * vec4(direction * distance_to_cloud, 1)).xyz;
        float altitude = cpCloudAltitude(p);
        vec3 drift;
#ifdef BLOCKY_CLOUDS
        float angle = BLOCKY_CLOUDS_WIND_ANGLE * degree;
        float speed = BLOCKY_CLOUDS_WIND_SPEED * CLOUDS_SCALE;
        vec3 w = cpWeights(p);
        drift = w.x * vec3(0, cos(angle), sin(angle))
            + w.y * vec3(cos(angle), 0, sin(angle))
            + w.z * vec3(cos(angle), sin(angle), 0);
        float offset = 3000.0;
#ifdef BLOCKY_CLOUDS_LAYER_2
        float blockHeight = (cpAltitude(p) - cpCloudBase()) * cpBlockUnits();
        if (abs(blockHeight - BLOCKY_CLOUDS_ALTITUDE_2) < abs(blockHeight - BLOCKY_CLOUDS_ALTITUDE)) offset += 3000.0;
#endif
        // Photon mirrors the vanilla cloud texture around its layer offset before adding wind.
        drift *= sign(p * cpNoiseScale() / CLOUDS_SCALE + offset);
#else
        float angle = CLOUDS_CUMULUS_WIND_ANGLE * degree;
        float speed = CLOUDS_CUMULUS_WIND_SPEED;
        if (altitude >= CLOUDS_CIRRUS_ALTITUDE) {
            angle = CLOUDS_CIRRUS_WIND_ANGLE * degree;
            speed = CLOUDS_CIRRUS_WIND_SPEED;
        } else if (altitude >= CLOUDS_ALTOCUMULUS_ALTITUDE) {
            angle = CLOUDS_ALTOCUMULUS_WIND_ANGLE * degree;
            speed = CLOUDS_ALTOCUMULUS_WIND_SPEED;
        }
        drift = vec3(cos(angle), 0, sin(angle));
#ifdef CLOUDS_NOCTILUCENT
        if (cpAltitude(p) >= cpNoctilucentBottom()) speed = 0.0;
#endif
#endif
        if (cwActive != 0) {
            float h = cpAltitude(p) / cpWeatherHeight;
            float layer = h > 0.70 ? 2.0 : h > 0.60 ? 1.0 : 0.0;
            p -= cwVelocity(p, layer) * cpWeatherDelta;
        } else p += drift * speed * cpDeltaTime / cpNoiseScale();
        vec4 clip = cpPreviousClipFromPlanet * vec4(p, 1);
        if (clip.w <= 0.0) return vec3(-1);
        return clip.xyz / clip.w * 0.5 + 0.5;
    }
