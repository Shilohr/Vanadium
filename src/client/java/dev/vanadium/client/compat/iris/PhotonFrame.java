package dev.vanadium.client.compat.iris;

import dev.vanadium.client.render.CelestialView;
import dev.vanadium.client.render.CubeSky;
import dev.vanadium.space.CelestialSystem;
import dev.vanadium.space.CelestialSystem.Body;
import dev.vanadium.space.PlanetAtmosphere;
import dev.vanadium.space.SolarShape;
import net.minecraft.client.Minecraft;
import net.minecraft.world.level.material.FogType;
import net.irisshaders.iris.gl.uniform.UniformHolder;
import net.irisshaders.iris.gl.uniform.UniformUpdateFrequency;
import net.irisshaders.iris.uniforms.CapturedRenderingState;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector2f;
import org.joml.Vector3f;

/** A snapshot per rendered frame, shared by all Photon programs, including previous-frame cloud transforms. */
public final class PhotonFrame {
	private static final Matrix4f planet = new Matrix4f(), moon = new Matrix4f(), previousClip = new Matrix4f();
	private static Matrix4f lastClip = new Matrix4f();
	private static CelestialSystem lastSystem;
	private static Object lastLevel;
	private static FogType lastFluid;
	private static double lastTicks;
	private static double lastWeatherSeconds;
	private static int sampledFrame = -2;
	private static int lastSurface;
	private static boolean valid, mediumChanged;
	private static float seconds, delta;
	private static float weatherDelta;
	private static final Vector3f lastCamera = new Vector3f();
	private static final Vector3f lastSolarOrigin = new Vector3f(Float.NaN);
	private static final Matrix4f[] solarSamples = {new Matrix4f(), new Matrix4f(), new Matrix4f(), new Matrix4f()};
	static final int EXTRA_BODIES = 16;
	private static java.util.List<Body> extras = java.util.List.of();
	private static String lastPrimary, lastSecondary;
	private static long lastImpact;

	private PhotonFrame() {}

	public static void reset() {
		valid = false;
		lastSystem = null;
		lastLevel = null;
		sampledFrame = -2;
	}

	public static void clearWorld() {
		reset();
		extras = java.util.List.of();
		PhotonMoonDepth.clear();
	}

	/** Native body meshes share the pack's reduced G-buffer viewport when temporal upscaling is enabled. */
	public static float renderScale() {
		return net.irisshaders.iris.Iris.getCurrentPack().map(pack -> {
			var options = pack.getShaderPackOptions().getOptionValues();
			return options.getBooleanValueOrDefault("TAA") && options.getBooleanValueOrDefault("TAAU")
				? Float.parseFloat(options.getStringValueOrDefault("TAAU_RENDER_SCALE")) : 1F;
		}).orElse(1F);
	}

	private static void sample() {
		int frame = net.irisshaders.iris.uniforms.SystemTimeUniforms.COUNTER.getAsInt();
		if (sampledFrame == frame) return;
		sampledFrame = frame;
		var client = Minecraft.getInstance();
		var system = CelestialView.system();
		var fluid = client.gameRenderer.mainCamera().getFogType();
		if (PhotonShaderPatch.active()) PhotonMoonDepth.prepare(system);
		planet.set(CelestialView.bodyFromScene(CelestialView.atmosphereBody()));
		moon.set(CelestialView.bodyFromScene(CelestialView.shaderMoon()));
		extras = system instanceof dev.vanadium.space.DynamicCelestialSystem
			? system.bodies().stream().filter(b -> !b.equals(CelestialView.atmosphereBody()) && !b.equals(CelestialView.shaderMoon()))
				.sorted(java.util.Comparator.comparingDouble(b -> CelestialView.bodyFromScene(b).getTranslation(new Vector3f()).lengthSquared()
					/ Math.max(1, (double) system.radius(b) * system.radius(b)))).limit(EXTRA_BODIES).toList()
			: java.util.List.of();
		Vector3f solarOrigin = CelestialView.sunOrigin();
		if (!solarOrigin.equals(lastSolarOrigin)) {
			var points = SolarShape.samples(new net.minecraft.world.phys.Vec3(solarOrigin), 16);
			for (int i = 0; i < points.length; i++)
				solarSamples[i / 4].setColumn(i % 4, new org.joml.Vector4f((float) points[i].x, (float) points[i].y, (float) points[i].z, 1));
			lastSolarOrigin.set(solarOrigin);
		}
		double ticks = CelestialView.ticks();
		Vector3f camera = planet.getTranslation(new Vector3f());
		double elapsed = ticks - lastTicks;
		int surface = CelestialView.airless() || CubeSky.orbit() > 0
			? dev.vanadium.client.render.PlanetView.revision() : 0;
		mediumChanged = lastLevel == client.level && lastSystem == system && lastFluid != null && lastFluid != fluid;
		valid = lastSystem == system && system != null && lastLevel == client.level && elapsed >= 0 && elapsed < 10
			&& camera.distance(lastCamera) < 128 && lastFluid == fluid
			&& lastSurface == surface;
		long impact = system instanceof dev.vanadium.space.DynamicCelestialSystem dynamic ? dynamic.simulation().sequence() : 0;
		String primary = CelestialView.atmosphereBody().id(), secondary = CelestialView.shaderMoon().id();
		valid &= primary.equals(lastPrimary) && secondary.equals(lastSecondary) && impact == lastImpact;
		lastPrimary = primary; lastSecondary = secondary; lastImpact = impact;
		lastSurface = surface;
		previousClip.set(lastClip);
		Matrix4f view = new Matrix4f(CapturedRenderingState.INSTANCE.getGbufferModelView());
		lastClip = new Matrix4f(CapturedRenderingState.INSTANCE.getGbufferProjection()).mul(view).mul(new Matrix4f(planet).invert());
		// Do not reset wind at midnight; all dimensions use the same authoritative clock.
		seconds = (float) (ticks / 20.0);
		delta = valid ? (float) (elapsed / 20.0) : 0;
		double weatherSeconds = dev.vanadium.client.render.WeatherView.seconds();
		weatherDelta = valid ? (float) Math.clamp(weatherSeconds - lastWeatherSeconds, 0, 0.5) : 0;
		lastWeatherSeconds = weatherSeconds;
		lastCamera.set(camera);
		lastTicks = ticks;
		lastSystem = system;
		lastLevel = client.level;
		// Underwater FOV and water-surface depth produce a different cloud history footprint.
		lastFluid = fluid;
	}

	public static void addUniforms(UniformHolder u) {
		var perFrame = UniformUpdateFrequency.PER_FRAME;
		u.uniform1i(perFrame, "cpActive", () -> CelestialView.active() ? 1 : 0);
		u.uniform1i(perFrame, "cpAirless", () -> CelestialView.airless() ? 1 : 0);
		u.uniformMatrix(perFrame, "cpPlanetFromScene", () -> { sample(); return planet; });
		u.uniformMatrix(perFrame, "cpMoonFromScene", () -> { sample(); return moon; });
		u.uniformMatrix(perFrame, "cpMoonFromPlanet", () -> { sample(); return new Matrix4f(moon).mul(new Matrix4f(planet).invert()); });
		u.uniform1i(perFrame, "cpExtraCount", () -> { sample(); return extras.size(); });
		for (int i = 0; i < EXTRA_BODIES; i++) {
			int index = i;
			u.uniformMatrix(perFrame, "cpExtraPose" + i, () -> {
				sample();
				return index >= extras.size() ? new Matrix4f() : CelestialView.bodyFromScene(extras.get(index)).mul(new Matrix4f(planet).invert());
			});
			u.uniform2f(perFrame, "cpExtraShape" + i, () -> {
				sample();
				return index >= extras.size() ? new Vector2f() : new Vector2f(CelestialView.system().radius(extras.get(index)), CelestialView.system().rounding(extras.get(index)));
			});
			u.uniform3f(perFrame, "cpExtraColor" + i, () -> { sample(); return index >= extras.size() ? new Vector3f() : color(extras.get(index)); });
		}
		u.uniform3f(perFrame, "cpMoonAlbedo", () -> color(CelestialView.shaderMoon()));
		u.uniformMatrix(perFrame, "cpPreviousClipFromPlanet", () -> { sample(); return previousClip; });
		u.uniform1i(perFrame, "cpHistoryValid", () -> { sample(); return valid ? 1 : 0; });
		u.uniform1i(perFrame, "cpMediumChanged", () -> { sample(); return mediumChanged ? 1 : 0; });
		u.uniform1f(perFrame, "cpTime", () -> { sample(); return seconds; });
		u.uniform1f(perFrame, "cpDeltaTime", () -> { sample(); return delta; });
		u.uniform1f(perFrame, "cpWeatherDelta", () -> { sample(); return weatherDelta; });
		u.uniform1f(perFrame, "cpRain", CelestialView::planetRain);
		u.uniform1f(perFrame, "cpThunder", CelestialView::planetThunder);
		u.uniform1f(perFrame, "cpPhase", CelestialView::phase);
		u.uniform1f(perFrame, "cpMoonSolarVisibility", () -> {
			var s = CelestialView.system();
			return s == null ? 1 : (float) s.sunlight(CelestialView.shaderMoon(), net.minecraft.world.phys.Vec3.ZERO, CelestialView.ticks());
		});
		u.uniform1f(perFrame, "cpMoonGlow", CelestialView::moonGlow);
		u.uniform1f(perFrame, "cpPlanetMoonLight", () -> {
			var s = CelestialView.system();
			return s == null ? 0 : (float) (s.illuminatedFraction(CelestialView.atmosphereBody(), net.minecraft.world.phys.Vec3.ZERO, CelestialView.ticks())
				* s.sunlight(CelestialView.shaderMoon(), net.minecraft.world.phys.Vec3.ZERO, CelestialView.ticks()));
		});
		u.uniform1f(perFrame, "cpSolarVisibility", CelestialView::sunlight);
		u.uniform1f(perFrame, "cpSunAngularRadius", CelestialView::sunAngularRadius);
		u.uniform3f(perFrame, "cpSunOrigin", CelestialView::sunOrigin);
		u.uniform1f(perFrame, "cpSunRadius", () -> CelestialView.active() ? (float) CelestialView.system().sunSize() : 1);
		for (int i = 0; i < solarSamples.length; i++) {
			int index = i;
			u.uniformMatrix(perFrame, "cpSolarSamples" + i, () -> { sample(); return solarSamples[index]; });
		}
		u.uniformMatrix3(perFrame, "cpSunFromPlanet", () -> {
			var s = CelestialView.system();
			return s == null ? new Matrix3f()
				: new Matrix3f().rotation(new org.joml.Quaternionf(SolarShape.fromSpace().mul(s.rotation(CelestialView.atmosphereBody(), CelestialView.ticks()))));
		});
		u.uniform3f(perFrame, "cpPlanetShape", () -> {
			var s = CelestialView.system();
			return s == null ? new Vector3f(256, 32, PlanetAtmosphere.height(256))
				: new Vector3f(s.radius(CelestialView.atmosphereBody()), s.rounding(CelestialView.atmosphereBody()),
					s.atmosphere(CelestialView.atmosphereBody()) ? atmosphereHeight(s.radius(CelestialView.atmosphereBody())) : 0);
		});
		u.uniform1f(perFrame, "cpWeatherHeight", () -> {
			var s = CelestialView.system();
			return PlanetAtmosphere.weatherHeight(s == null ? 256 : s.radius(CelestialView.atmosphereBody()));
		});
		u.uniform2f(perFrame, "cpMoonShape", () -> {
			var s = CelestialView.system();
			return s == null ? new Vector2f(70, 8) : new Vector2f(s.radius(CelestialView.shaderMoon()), s.rounding(CelestialView.shaderMoon()));
		});
		u.uniform3f(perFrame, "cpSunPlanet", () -> {
			var s = CelestialView.system();
			if (s == null) return new Vector3f(0, 1, 0);
			sample();
			var sun = s.sunDirection(CelestialView.atmosphereBody(), new net.minecraft.world.phys.Vec3(planet.getTranslation(new Vector3f())), CelestialView.ticks());
			return new Vector3f((float) sun.x, (float) sun.y, (float) sun.z);
		});
		u.uniformMatrix3(perFrame, "cpStarsFromScene", () -> CelestialView.stars().transpose());
		u.uniform3f(perFrame, "cpLightScene", CubeSky::shadowDirection);
		u.uniform3f(perFrame, "cpSurfaceUp", CubeSky::surfaceUp);
		u.uniform1f(perFrame, "cpLightIsSun", () -> CubeSky.shadowLightSign() > 0 ? 1 : 0);
		u.uniformMatrix3(perFrame, "cpSceneFromView", () -> new Matrix3f(CapturedRenderingState.INSTANCE.getGbufferModelView()).transpose());
	}

	private static Vector3f color(Body body) {
		var system = CelestialView.system();
		int rgb = system instanceof dev.vanadium.space.DynamicCelestialSystem dynamic ? dynamic.state(body).definition.material().color : 0x9b9b9b;
		return new Vector3f((rgb >> 16 & 255) / 255F, (rgb >> 8 & 255) / 255F, (rgb & 255) / 255F);
	}

	/** Shared with orbital clearance; cloud placement uses the independent weather envelope. */
	public static float atmosphereHeight(int radius) { return PlanetAtmosphere.height(radius); }
}
