package dev.vanadium.client.compat.iris;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;

/**
 * Source adapter for Photon v1.4. The pack archive stays intact; Iris receives the adapted sources.
 * A fingerprint of every edited file is checked before any edit, so a changed pack cannot take half an adapter.
 */
public final class PhotonShaderPatch {
	private static final Map<Path, Boolean> CHECKED = new HashMap<>();
	private static final Map<String, String> RESOURCES = new HashMap<>();
	private static boolean pending, active;

	private PhotonShaderPatch() {}
	public static boolean active() { return active; }
	public static void finishPack() {
		active = pending;
		pending = false;
		CHECKED.clear();
		PhotonFrame.reset();
		if (active) org.slf4j.LoggerFactory.getLogger("vanadium").info("Photon v1.4: finite planetary clouds and atmosphere enabled");
	}

	private static String resource(String name) {
		return shader("compat/photon/" + name);
	}

	static String shader(String name) {
		return RESOURCES.computeIfAbsent(name, key -> {
			try (var in = PhotonShaderPatch.class.getResourceAsStream("/assets/vanadium_worlds/shaders/" + key)) {
				if (in == null) throw new IllegalStateException("Missing Photon adapter resource: " + key);
				return new String(in.readAllBytes(), StandardCharsets.UTF_8);
			} catch (IOException e) { throw new UncheckedIOException(e); }
		});
	}

	private static boolean supported(Path root) {
		return CHECKED.computeIfAbsent(root, directory -> {
			try {
				if (!Files.isRegularFile(directory.resolve("program/d1_clouds.fsh"))) return false;
				for (String line : resource("sources.sha256").split("\n")) {
					if (line.isBlank()) continue;
					String[] entry = line.split("  ", 2);
					String text = Files.readString(directory.resolve(entry[1])).replace("\r\n", "\n");
					String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
					if (!hash.equals(entry[0])) return false;
				}
				return true;
			} catch (IOException | java.security.NoSuchAlgorithmException e) { return false; }
		});
	}

	/** Iris uses each registered name as a field declaration in the frame block. Array subscripts are invalid there. */
	private static String bodyUniforms(String type, String name) {
		StringBuilder code = new StringBuilder();
		for (int i = 0; i < PhotonFrame.EXTRA_BODIES; i++) {
			code.append("uniform ").append(type).append(' ').append(name).append(i).append(";\n");
		}
		code.append(type).append(' ').append(name).append("(int i) {\n");
		for (int i = 0; i < PhotonFrame.EXTRA_BODIES - 1; i++) {
			code.append("    if (i == ").append(i).append(") return ").append(name).append(i).append(";\n");
		}
		return code.append("    return ").append(name).append(PhotonFrame.EXTRA_BODIES - 1).append(";\n}\n").toString();
	}

	public static String patch(Path path, String source) {
		Path root = path.getParent();
		while (root != null && (root.getFileName() == null || !root.getFileName().toString().equals("shaders"))) root = root.getParent();
		if (root == null || !supported(root)) return source;
		pending = true;
		String name = root.relativize(path).toString().replace('\\', '/');
		if (name.equals("include/global.glsl")) return source + "\n" + shader("include/solar.glsl") + "\n"
			+ bodyUniforms("mat4", "cpExtraPose") + bodyUniforms("vec2", "cpExtraShape") + bodyUniforms("vec3", "cpExtraColor")
			+ resource("geometry.glsl").replace("// VANADIUM_SURFACE_INCLUDE",
				shader("include/planet_surface.glsl") + "\n" + shader("include/surface_detail.glsl") + "\n" + shader("include/weather.glsl"));

		// Photon's world_age is camera-local solar time; the cloud field instead follows the shared clock.
		if (name.startsWith("program/")) {
			source = source.replace("uniform float world_age;", "uniform float world_age;\n#define world_age (cpActive != 0 ? cpTime : world_age)");
		}
		switch (name) {
			case "program/gbuffers_all_solid.fsh" -> {
				source = source.replace("encode_unit_vector(flat_normal)",
					"encode_unit_vector(cpActive != 0 ? vanadium_faceTurn * flat_normal : flat_normal)")
					.replace("encode_unit_vector(detailed_normal)",
						"encode_unit_vector(cpActive != 0 ? vanadium_faceTurn * detailed_normal : detailed_normal)");
			}
			case "include/sky/projection.glsl" ->
				source = inject(source, "vec2 project_sky(", "    if (cpActive != 0) direction = vanadium_faceTurn * direction;\n");
			case "include/sky/atmosphere.glsl" -> {
				source = source.replace("1.0, sun_angular_radius)", "1.0, (cpActive != 0 ? cpSunAngularRadius : sun_angular_radius))");
				source = source.replace("#if defined ATMOSPHERE_SCATTERING_LUT\nvec3 atmosphere_scattering_uv",
					resource("atmosphere.glsl") + "\n#if defined ATMOSPHERE_SCATTERING_LUT\nvec3 atmosphere_scattering_uv");
				source = inject(source, "vec3 atmosphere_scattering(\n    vec3 ray_dir,\n    vec3 light_dir,", """
					    if (cpActive != 0) return cpSceneAir(vec3(0), ray_dir, cpFar)[0];
					""");
				source = inject(source, "vec3 atmosphere_scattering(\n    vec3 ray_dir,\n    vec3 sun_color,", """
					    if (cpActive != 0) return cpSceneAir(vec3(0), ray_dir, cpFar)[0];
					""");
			}
			case "include/sky/clouds/cumulus.glsl" -> {
				source = source.replace("float r = length(pos);", "float r = cpActive != 0 ? planet_radius + cpCloudAltitude(pos) : length(pos);");
				// The camera-centred coverage cache cannot represent a distant planet or a folded face.
				source = source.replace("#if defined CLOUDS_USE_LOCAL_COVERAGE_MAP", "#if defined CLOUDS_USE_LOCAL_COVERAGE_MAP && !defined VANADIUM_PHOTON_GEOMETRY");
				source = source.replace("float density = clouds_cumulus_local_coverage(pos.xz);", """
					    vec3 w = cpWeights(pos);
					    vec3 field = pos * cpNoiseScale();
					    float density = cpActive != 0
					        ? clouds_cumulus_local_coverage(field.yz) * w.x + clouds_cumulus_local_coverage(field.xz) * w.y + clouds_cumulus_local_coverage(field.xy) * w.z
					        : clouds_cumulus_local_coverage(pos.xz);
					""");
				source = source.replace("pos.xz += cameraPosition.xz * CLOUDS_SCALE + wind.xz;",
					"if (cpActive != 0) pos = pos * cpNoiseScale() + wind; else pos.xz += cameraPosition.xz * CLOUDS_SCALE + wind.xz;");
			}
			case "include/sky/clouds/coverage_map.glsl" ->
				source = source.replace("pos += cameraPosition.xz * CLOUDS_SCALE;", "if (cpActive == 0) pos += cameraPosition.xz * CLOUDS_SCALE;");
			case "include/sky/clouds/altocumulus.glsl" -> {
				source = source.replace("float r = length(pos);", "float r = cpActive != 0 ? planet_radius + cpCloudAltitude(pos) : length(pos);");
				source = source.replace("pos.xz += cameraPosition.xz * CLOUDS_SCALE + wind_velocity * world_age;", """
					    vec3 cpW = cpWeights(pos);
					    if (cpActive != 0) pos *= cpNoiseScale();
					    pos.xz += (cpActive == 0 ? cameraPosition.xz * CLOUDS_SCALE : vec2(0)) + wind_velocity * world_age;
					""");
				for (String[] sample : new String[][] {{"0.000005", "0.01"}, {"0.000047", "0.3"}, {"0.0001", "0.6"}}) {
					String call = "texture(noisetex, (" + sample[0] + " / CLOUDS_ALTOCUMULUS_SIZE) * pos.xz + " + sample[1] + ")";
					source = source.replace(call, "(cpActive != 0 ? cpNoise(noisetex, pos, cpW, " + sample[0]
						+ " / CLOUDS_ALTOCUMULUS_SIZE, vec2(" + sample[1] + ")) : " + call + ")");
				}
			}
			case "include/sky/clouds/cirrus.glsl" ->
				source = source.replace("coord = coord + cameraPosition.xz * CLOUDS_SCALE;", "if (cpActive == 0) coord += cameraPosition.xz * CLOUDS_SCALE;")
					.replace("mix(1.0, 0.75, day_factor)", "mix(1.0, 0.75, cpActive != 0 ? 1.0 : day_factor)");
			case "include/sky/clouds/cumulus_congestus.glsl" -> {
				source = source.replace("INCLUDe_SKY_CLOUDS", "INCLUDE_SKY_CLOUDS");
				source = source.replace("float r = length(pos);",
					"float r = cpActive != 0 ? planet_radius + (cpAltitude(pos) - cpCloudBase()) * cpCongestusUnits() : length(pos);");
				source = source.replace("pos.xz += cameraPosition.xz * CLOUDS_SCALE;",
					"vec3 cpW = cpWeights(pos);\n    if (cpActive != 0) pos *= cpNoiseScale(); else pos.xz += cameraPosition.xz * CLOUDS_SCALE;");
				source = source.replace("float density = 1.5", """
					    if (cpActive != 0) noise = cpNoise(noisetex, pos, cpW, 0.000003 / CLOUDS_CUMULUS_CONGESTUS_SIZE,
					        wind_velocity * (world_age + 50.0 * sqr(altitude_fraction)) * (0.000003 / CLOUDS_CUMULUS_CONGESTUS_SIZE)).w;
					    float density = 1.5
					""");
				source = source.replace("density *= 4.0 * distance_fraction * (1.0 - distance_fraction);",
					"if (cpActive == 0) density *= 4.0 * distance_fraction * (1.0 - distance_fraction);");
			}
			case "include/sky/blocky_clouds.glsl" -> {
				source = source.replace("depthtex2,", "cpBlockCloudTex,");
				source = source.replace("float blocky_clouds_optical_depth(", "#ifndef CP_BLOCKY_DENSITY_ONLY\nfloat blocky_clouds_optical_depth(")
					.replace("#endif // INCLUDE_SKY_BLOCKY_CLOUDS", "#endif\n#endif // INCLUDE_SKY_BLOCKY_CLOUDS");
				source = inject(source, "vec4 raymarch_blocky_clouds(", "    if (cpActive != 0) return vec4(0, 0, 0, 1);\n");
			}
			case "include/sky/clouds.glsl" -> {
				source = source.replace("bool clouds_early_exit(", """
					#ifdef BLOCKY_CLOUDS
					#define CP_BLOCKY_DENSITY_ONLY
					#include "/include/sky/blocky_clouds.glsl"
					#endif
					bool clouds_early_exit(
					""");
				source = source.replace("bool clouds_early_exit(", resource("clouds.glsl") + "\nbool clouds_early_exit(");
				source = inject(source, "CloudsResult draw_clouds(", """
					    if (cpActive != 0) return cpDrawClouds(ray_dir, distance_to_terrain, dither);
					#ifdef BLOCKY_CLOUDS
					    return clouds_not_hit;
					#endif
					""");
			}
			case "include/weather/core.glsl" -> {
				source = source.replace("temperature -= 0.2 * time_sunrise + 0.2 * time_midnight;", "if (cpActive == 0) temperature -= 0.2 * time_sunrise + 0.2 * time_midnight;");
				source = source.replace("(biome_temperature - 0.6)", "((cpActive != 0 ? 0.6 : biome_temperature) - 0.6)")
					.replace("(biome_humidity + 0.2)", "((cpActive != 0 ? 0.5 : biome_humidity) + 0.2)")
					.replace("humidity += wetness;", "humidity += cpActive != 0 ? cpRain : wetness;")
					.replace("wind += 0.33 * wetness;", "wind += 0.33 * (cpActive != 0 ? cpRain : wetness);");
			}
			case "include/weather/clouds.glsl" -> {
				source = source.replace("rainStrength", "(cpActive != 0 ? cpRain : rainStrength)")
					.replace("dampen(day_factor)", "dampen(cpActive != 0 ? 1.0 : day_factor)")
					.replace("abs(sun_dir.y)", "(cpActive != 0 ? 1.0 : abs(sun_dir.y))")
					.replace("float(worldDay)", "(cpActive != 0 ? floor(cpTime / 1200.0) : float(worldDay))");
			}
			case "include/sky/sky.glsl" -> {
				source = source.replace("vec3 draw_sky(\n    vec3 ray_dir,", resource("reflections.glsl") + "\nvec3 draw_sky(\n    vec3 ray_dir,");
				source = source.replace("vec3 atmosphere = atmosphere_scattering(", "vec3 atmosphere = cpActive != 0 ? vec3(0) : atmosphere_scattering(");
				source = inject(source, "vec3 draw_sky(\n    vec3 ray_dir,", resource("sky.glsl"));
				source = inject(source, "vec4 get_clouds_and_aurora(", """
					    if (cpActive != 0) {
					        CloudsResult result = cpDrawClouds(ray_dir, -1.0, 0.5);
					        clouds_apparent_distance = result.apparent_distance / CLOUDS_SCALE;
					        return vec4(result.scattering.xyz, result.transmittance);
					    }
					""");
			}
			case "include/sky/stars.glsl" -> source = source.replace("smoothstep(-0.2, 0.05, -sun_dir.y)",
				"(cpActive != 0 ? 1.0 : smoothstep(-0.2, 0.05, -sun_dir.y))");
			case "program/d1_clouds.fsh" -> {
				source = source.replace("#ifndef BLOCKY_CLOUDS", "#if !defined BLOCKY_CLOUDS || defined VANADIUM_PHOTON_GEOMETRY");
				source = source.replace("vec3 clear_sky = atmosphere_scattering(", "vec3 clear_sky = cpActive != 0 ? vec3(0) : atmosphere_scattering(");
				source = source.replace("clouds *= crepuscular_rays.w;", "if (cpActive == 0) clouds *= crepuscular_rays.w;")
					.replace("clouds.rgb += crepuscular_rays.xyz;", "if (cpActive == 0) clouds.rgb += crepuscular_rays.xyz;")
					.replace("clouds.xyz += draw_aurora(ray_dir, dither) * clouds.w;", "if (cpActive == 0) clouds.xyz += draw_aurora(ray_dir, dither) * clouds.w;");
			}
			case "program/d4_deferred_shading.fsh" ->
				source = source.replace("vec3 atmosphere = atmosphere_scattering(", "vec3 atmosphere = cpActive != 0 ? vec3(0) : atmosphere_scattering(");
			case "program/c4_taa_exposure.fsh" ->
				source = source.replace("current_color = mix(history_color, current_color, alpha);", """
					    // A fluid crossing changes fog and underwater FOV across the entire image.
					    // Keep normal TAA accumulation on subsequent frames, including exposure history.
					    if (cpActive != 0 && cpMediumChanged != 0) { alpha = 1.0; pixel_age = 1.0; }
					    current_color = mix(history_color, current_color, alpha);
					""");
			case "program/p0_clouds_prep.fsh" ->
				source = source.replace("fragment_color.xy = vec2(1.0);", "fragment_color.xy = cpActive != 0 ? render_cloud_shadow_map(uv) : vec2(1.0);");
			case "program/d2_clouds_upscaling.fsh" -> {
				source = inject(source, "vec3 reproject_clouds(", resource("reprojection.glsl"));
				source = source.replace("disocclusion = disocclusion || world_age_changed;",
					"disocclusion = disocclusion || (cpActive != 0 ? cpHistoryValid == 0 : world_age_changed);");
				source = source.replace("history.z = ambient_scattering;", "history_data.z = ambient_scattering;");
				source = source.replace("    // Early exit if clouds covered by terrain", """
					    if (cpActive != 0) {
					        if (cpHistoryValid == 0) closest_distance = apparent_distance;
					        vec3 dir = mat3(cpPlanetFromScene) * normalize(mat3(gbufferModelViewInverse) * screen_to_view_space(vec3(uv, 1.0), false));
					        vec3 origin = cpPlanetFromScene[3].xyz;
					        vec2 hit = cpInterval(origin, dir, cpPlanetShape.x - cpPlanetShape.y, cpPlanetShape.y + cpPlanetShape.z);
					        if (hit.y <= hit.x || cpOpaqueStop(origin, dir, cpFar) <= hit.x) {
					            clouds_history = vec4(0, 0, 0, 1);
					            clouds_data = vec3(1e6, 0, 0);
					            return;
					        }
					    }
					    // Early exit if clouds covered by terrain
					""");
			}
			case "include/fog/overworld/raymarched.glsl" ->
				source = inject(source, "mat2x3 raymarch_air_fog(", """
					    if (cpActive != 0) {
					        if (sky) return mat2x3(vec3(0), vec3(1));
					        vec3 segment = world_end_pos - world_start_pos;
					        return cpSceneAir(world_start_pos - cameraPosition, normalize(segment), length(segment));
					    }
					""");
			case "include/fog/overworld/analytic.glsl" ->
				source = inject(source, "mat2x3 air_fog_analytic(", """
					    if (cpActive != 0) {
					        if (sky) return mat2x3(vec3(0), vec3(1));
					        vec3 segment = ray_end_world - ray_origin_world;
					        return cpSceneAir(ray_origin_world - cameraPosition, normalize(segment), length(segment));
					    }
					""");
			case "include/fog/simple_fog.glsl" ->
				source = inject(source, "float border_fog(", "    if (cpActive != 0) return 1.0;\n");
			case "include/fog/water_fog_vl.glsl" -> {
				source = source.replace("float LoV = dot(world_dir, light_dir);", """
					    float LoV = dot(world_dir, light_dir);
					    // The current body's smooth surface normal, in scene space (also valid on the moon).
					    vec3 cpWaterUp = cpActive != 0 ? cpSurfaceUp : vec3(0, 1, 0);
					    float cpWaterElevation = dot(light_dir, cpWaterUp);
					""");
				source = source.replace("float depth0 = texelFetch(shadowtex0, shadow_texel, 0).x;", """
					        bool cpShadowInBounds = all(greaterThanEqual(shadow_texel, ivec2(0)))
					            && all(lessThan(shadow_texel, textureSize(shadowtex0, 0)));
					        float depth0 = cpActive != 0 && !cpShadowInBounds ? shadow_screen_pos.z : texelFetch(shadowtex0, shadow_texel, 0).x;
					""");
				source = source.replace("float depth1 = texelFetch(shadowtex1, shadow_texel, 0).x;",
					"float depth1 = cpActive != 0 && !cpShadowInBounds ? 1.0 : texelFetch(shadowtex1, shadow_texel, 0).x;");
				source = source.replace("distance_traveled * light_dir.y", "distance_traveled * (cpActive != 0 ? max(cpWaterElevation, 0.0) : light_dir.y)");
				source = source.replace("max0(eyeAltitude - world_pos.y)",
					"(cpActive != 0 ? max0(dot(world_start_pos - world_pos, cpWaterUp)) : max0(eyeAltitude - world_pos.y))");
				source = source.replace("vec3 light_transmittance", """
					        // A moon can be below the horizon at night. Negative optical distance would
					        // amplify absorption (especially red) instead of attenuating the skylight.
					        if (cpActive != 0) distance_traveled_sky = max(0.0, distance_traveled_sky);
					        vec3 light_transmittance
					""");
				source = source.replace("* shadow;", "* shadow * (cpActive != 0 ? smoothstep(0.0, 0.05, cpWaterElevation) : 1.0);");
			}
			case "include/lighting/colors/light_color.glsl" ->
				source = inject(source, "vec3 get_light_color()", """
					    if (cpActive != 0) {
					        vec3 direct = cpLightIsSun > 0.5 ? sunlight_color * (7.0 * SUN_I) * (cpAirless != 0 ? cpSolarVisibility : 1.0)
					            : get_moon_tint() * (0.66 * MOON_I) * cpPhase;
					        if (cpAirless == 0 && cpLightIsSun > 0.5) direct *= cpSunTransmission(cpPlanetFromScene[3].xyz);
					        return direct;
					    }
					""");
			case "include/lighting/specular_lighting.glsl" -> {
				source = inject(source, "vec3 get_specular_highlight(", """
					#ifdef SKY_REFLECTIONS
					    // Smooth reflections already contain the physical solar/lunar silhouettes and cloud occlusion.
					    if (cpActive != 0 && cpAirless == 0 && cpLightIsSun < 0.5) return vec3(0);
					    if (cpActive != 0 && cpLightIsSun > 0.5 && material.roughness <= 0.04) return vec3(0);
					#if defined SSR_ROUGHNESS_SUPPORT && defined SPECULAR_MAPPING
					    if (cpActive != 0 && cpLightIsSun > 0.5) return vec3(0);
					#endif
					#endif
					""");
				source = source.replace("= (sunAngle < 0.5) ? sun_angular_radius : moon_angular_radius;",
					"= cpActive != 0 ? (cpLightIsSun > 0.5 ? cpSunAngularRadius : moon_angular_radius) : (sunAngle < 0.5 ? sun_angular_radius : moon_angular_radius);")
					.replace("if (sunAngle > 0.5 && moonPhase == 4)", "if (cpActive == 0 && sunAngle > 0.5 && moonPhase == 4)");
				source = source.replace("return min((NoL * d * v) * fresnel * albedo_tint, vec3(specular_max_value));", """
					    float weight = 1.0;
					#ifdef SKY_REFLECTIONS
					    if (cpActive != 0 && cpLightIsSun > 0.5) weight = smoothstep(0.04, 0.16, material.roughness);
					#endif
					    return weight * min((NoL * d * v) * fresnel * albedo_tint, vec3(specular_max_value));
					""");
			}
			case "include/lighting/cloud_shadows.glsl" -> {
				source = source.replace("#include \"/include/sky/clouds/altocumulus.glsl\"", "#include \"/include/sky/clouds.glsl\"");
				source = inject(source, "float get_cloud_shadows(", """
					    if (cpActive != 0 && (cpAirless != 0 || cpAltitude((cpPlanetFromScene * vec4(scene_pos, 1)).xyz) >= 0.8 * cpWeatherHeight)) return 1.0;
					""");
				source = source.replace("float cloud_shadow_fade = smoothstep(0.05, 0.15, light_dir.y)",
					"float cloud_shadow_fade = (cpActive != 0 ? 1.0 : smoothstep(0.05, 0.15, light_dir.y))");
				source = source.replace("* clamp01(1.0 - altitude_fraction);", "* (cpActive != 0 ? 1.0 : clamp01(1.0 - altitude_fraction));");
				source = source.replace("float r = planet_radius\n        + (scene_pos.y + eyeAltitude - SEA_LEVEL) * CLOUDS_SCALE;",
					"float r = planet_radius + (cpActive != 0 ? cpCloudAltitude((cpPlanetFromScene * vec4(scene_pos, 1)).xyz) : (scene_pos.y + eyeAltitude - SEA_LEVEL) * CLOUDS_SCALE);");
				source = inject(source, "vec2 render_cloud_shadow_map(", resource("shadows.glsl"));
			}
			case "shaders.properties" -> {
				source += "\ncustomTexture.cpBlockCloudTex=minecraft:textures/environment/clouds.png\n";
				for (String axis : new String[] {"x", "y", "z"}) {
					int row = axis.equals("x") ? 0 : axis.equals("y") ? 1 : 2;
					source = source.replace("variable.float.light_dir_" + axis + " = if(sunAngle < 0.5, sun_dir_" + axis + ", moon_dir_" + axis + ")",
						"variable.float.light_dir_" + axis + " = shadowModelViewInverse.2." + row);
					source = source.replace("variable.float.view_light_dir_" + axis + " = if(sunAngle < 0.5, view_sun_dir_" + axis + ", view_moon_dir_" + axis + ")",
						"variable.float.view_light_dir_" + axis + " = gbufferModelView.0." + row + " * shadowModelViewInverse.2.0 + gbufferModelView.1." + row
							+ " * shadowModelViewInverse.2.1 + gbufferModelView.2." + row + " * shadowModelViewInverse.2.2");
				}
			}
			default -> {}
		}
		return source;
	}

	private static String inject(String source, String function, String body) {
		int start = source.indexOf(function);
		if (start < 0) throw new IllegalStateException("Photon adapter anchor missing: " + function);
		int brace = source.indexOf('{', start) + 1;
		return source.substring(0, brace) + "\n" + body + source.substring(brace);
	}
}
