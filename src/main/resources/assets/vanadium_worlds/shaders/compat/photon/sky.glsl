    if (cpActive != 0) {
        vec3 o = cpPlanetFromScene[3].xyz;
        vec3 d = normalize(mat3(cpPlanetFromScene) * ray_dir);
        float stop = cpOpaqueStop(o, d, cpFar);
        mat2x3 air = cpAir(o, d, stop, 0.5);
        vec3 background = vec3(0);
#if defined PROGRAM_DEFERRED4
        // Retain the finite planet/moon meshes. The solar emitter is shared with the reflection sky.
        background = texelFetch(colortex0, ivec2(gl_FragCoord.xy), 0).rgb;
        vec3 solar = cpSolarCube(d);
        if (stop >= cpFar * 0.5) background += solar;
#else
        background = cpReflectionBackground(o, d, stop);
#endif
        if (stop >= cpFar * 0.5) {
            vec3 celestial = cpStarsFromScene * ray_dir;
            float night = exp(-256.0 * dot(air[0], vec3(0.2126, 0.7152, 0.0722)));
#ifdef STARS
            background += draw_stars(celestial, 0.0) * night;
#endif
#ifdef GALAXY
            float luminance;
            background += draw_galaxy(celestial, luminance) * night;
#endif
        }
        vec3 color = background * air[1] + air[0];
        return color * clouds_and_aurora.a + clouds_and_aurora.rgb;
    }
