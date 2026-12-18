package dev.vanadium.weather;

import java.nio.ByteBuffer;
import net.minecraft.world.phys.Vec3;
import static dev.vanadium.weather.WeatherGrid.*;

/**
 * Bounded semi-Lagrangian moisture/temperature transport with condensation, rainout and terrain uplift.
 * This is an intentionally coarse weather model, not a fluid-dynamics or climate simulation.
 */
public final class WeatherModel {
	public static final int STEP = 20, SYNC = 40;
	private static final int STATE_CHANNELS = 5;
	public final int radius, rounding;
	public final long seed;
	private final Vec3[] points = new Vec3[COUNT], normals = new Vec3[COUNT];
	// Geography: ocean fraction, biome moisture, biome temperature, elevation above sea / 256.
	private float[] geography = new float[COUNT * 4];
	// Prognostic state: water vapour, temperature, cloud water, precipitation, convective activity.
	private float[] state = new float[COUNT * STATE_CHANNELS], next = new float[state.length];
	public long age;
	public int remainder, overrideTicks, overrideMode = -1;
	private float clearForce, rainForce, stormForce;
	public boolean mapped;

	public WeatherModel(int radius, int rounding, long seed) {
		this.radius = radius; this.rounding = rounding; this.seed = seed;
		for (int i = 0; i < COUNT; i++) {
			Vec3 d = DIRECTIONS[i].normalize();
			points[i] = surface(d, radius, rounding);
			normals[i] = normal(points[i], radius - rounding);
			double moisture = noise(d.scale(3.5), seed);
			geography[4 * i] = 0.4F;
			geography[4 * i + 1] = (float) moisture;
			geography[4 * i + 2] = clamp(0.7 - 0.35 * Math.abs(d.dot(AXIS)));
			state[5 * i] = clamp(0.25 + 0.65 * moisture);
			state[5 * i + 1] = geography[4 * i + 2];
			state[5 * i + 2] = smooth(0.43, 0.85, moisture);
			state[5 * i + 3] = smooth(0.75, 0.95, moisture);
			state[5 * i + 4] = state[5 * i + 3] * geography[4 * i + 2];
		}
	}

	public void geography(float[] map) {
		if (map.length != geography.length) throw new IllegalArgumentException("Climate map length");
		for (float v : map) if (!Float.isFinite(v)) throw new IllegalArgumentException("Climate map value");
		geography = map.clone();
		mapped = true;
	}

	public void override(int mode, int duration) {
		if (mode < 0 || mode > 2 || duration < 1) throw new IllegalArgumentException("Weather override");
		overrideMode = mode; overrideTicks = duration;
	}

	/** Weather uses elapsed simulation ticks, never the solar clock, so /time cannot reset or teleport storms. */
	public void tick(boolean cycling, Vec3 sun) {
		boolean forced = overrideTicks > 0;
		clearForce = approach(clearForce, forced && overrideMode == 0 ? 1 : 0);
		rainForce = approach(rainForce, forced && overrideMode > 0 ? 1 : 0);
		stormForce = approach(stormForce, forced && overrideMode == 2 ? 1 : 0);
		// Vanilla commands still change weather while advance_weather is false; their duration remains paused.
		if (!cycling) return;
		age++;
		if (forced) overrideTicks--;
		if (++remainder >= STEP) { remainder = 0; advance(sun); }
	}

	private static float approach(float a, float b) { return a < b ? Math.min(b, a + 0.01F) : Math.max(b, a - 0.01F); }

	/** Circulation about the real diagonal spin axis, projected onto the rounded cube's tangent plane. */
	public Vec3 wind(Vec3 p) {
		Vec3 d = p.normalize(), n = normal(p, radius - rounding);
		double latitude = d.dot(AXIS), seconds = age / 20.0;
		Vec3 east = AXIS.cross(d);
		Vec3 north = AXIS.subtract(d.scale(latitude));
		double zonal = 0.65 - 1.1 * Math.cos(latitude * Math.PI * 2);
		Vec3 pressure = new Vec3(Math.sin(d.z * 5 + seconds / 480 + seedPhase()),
			Math.sin(d.x * 5 + seconds / 610 + seedPhase()), Math.sin(d.y * 5 + seconds / 530 + seedPhase()));
		Vec3 v = east.scale(zonal).add(north.scale(-0.22 * Math.sin(latitude * Math.PI * 3))).add(d.cross(pressure).scale(0.45));
		return v.subtract(n.scale(v.dot(n))).scale(Math.clamp(radius * 0.003, 0.25, 8));
	}

	public double seedPhase() { return (seed & 65535) * (Math.PI * 2 / 65536); }

	private void advance(Vec3 sun) {
		for (int i = 0; i < COUNT; i++) {
			Vec3 p = points[i], d = p.normalize(), velocity = wind(p);
			Vec3 upstream = foot(p.subtract(velocity), radius, rounding);
			Address back = address(upstream);
			double humidity = back.sample(state, 5, 0), temperature = back.sample(state, 5, 1);
			double cloud = back.sample(state, 5, 2), rain = back.sample(state, 5, 3), storm = back.sample(state, 5, 4);
			double sea = geography[i * 4], wet = geography[i * 4 + 1], climate = geography[i * 4 + 2];
			double elevation = geography[i * 4 + 3];
			double lift = Math.clamp((elevation - back.sample(geography, 4, 3)) * 18, -0.25, 0.25);
			double heat = Math.max(-0.2, normals[i].dot(sun));
			double targetTemperature = clamp(climate + (0.12 * heat - 0.035) * (1 - sea * 0.8) - Math.max(0, elevation) * 0.08);
			temperature += (targetTemperature - temperature) * 0.008;
			// Ocean evaporation supplies transported water. Dry land removes it; terrain cannot create water.
			double source = (sea * 0.0025 * (0.5 + temperature) + wet * 0.0004) * Math.max(0, 1 - humidity);
			humidity = Math.clamp(humidity + source - (1 - sea) * (1 - wet) * 0.0012, 0, 1.2);
			// Advecting, slowly evolving pressure waves organize cloud decks/fronts rather than independent patches.
			double phase = age / 24000.0 + seedPhase();
			Vec3 shifted = d.scale(3.6).add(Math.sin(phase) * 0.7, Math.cos(phase * 0.7) * 0.7, Math.sin(phase * 0.5) * 0.7);
			double pressure = noise(shifted, seed ^ 0x77656174686572L);
			double front = smooth(0.48, 0.7, pressure);
			double saturation = 0.66 + temperature * 0.16 - front * 0.28 - lift;
			double condensed = Math.max(0, humidity - saturation) * 0.065;
			double evaporated = Math.min(cloud * 0.015, Math.max(0, saturation - humidity) * 0.025);
			humidity += evaporated * 0.3 - condensed * 0.3;
			// Subsiding air disperses decks between fronts. Even a water world must not lock into permanent overcast.
			cloud = Math.clamp(cloud + condensed - evaporated - rain * 0.004 - cloud * (1 - front) * 0.006, 0, 1);
			double convection = smooth(0.4, 0.7, temperature) * smooth(0.45, 0.65, humidity)
				* Math.max(front, smooth(0.15, 0.8, heat)) * smooth(0.35, 0.75, cloud);
			storm += (convection - storm) * 0.018;
			double rainTarget = smooth(0.42, 0.85, cloud) * smooth(0.45, 0.7, humidity) * (0.6 + 0.4 * storm);
			rain += (rainTarget - rain) * 0.035;
			humidity -= rain * 0.0018;
			int j = i * 5;
			next[j] = clamp(humidity); next[j + 1] = clamp(temperature); next[j + 2] = clamp(cloud);
			next[j + 3] = clamp(rain); next[j + 4] = clamp(storm);
		}
		float[] old = state; state = next; next = old;
	}

	public Snapshot snapshot() {
		float[] result = new float[COUNT * CHANNELS];
		for (int i = 0; i < COUNT; i++) {
			int s = 5 * i, o = CHANNELS * i;
			float humidity = state[s], temperature = state[s + 1], cloud = state[s + 2];
			float rain = (state[s + 3] * (1 - rainForce) + rainForce) * (1 - clearForce);
			float storm = (state[s + 4] * (1 - rainForce) + stormForce) * (1 - clearForce);
			float low = smooth(0.04, 0.65, cloud) * (1 - clearForce * 0.55F);
			low = Math.max(low, Math.max(rainForce, smooth(0.03, 0.35, rain) * 0.98F));
			// Rain occupies the saturated portion of a deck; mid/high cloud spreads ahead of its rain-producing core.
			result[o] = clamp(low);
			result[o + 1] = clamp(smooth(0.22, 0.8, cloud) * 0.65 + storm * 0.3);
			result[o + 2] = clamp(smooth(0.3, 0.85, humidity) * (0.2 + 0.6 * cloud) + storm * 0.2);
			result[o + 3] = clamp(rain); result[o + 4] = clamp(storm);
			result[o + 5] = humidity; result[o + 6] = temperature;
			result[o + 7] = clamp(storm * 0.8 + Math.max(0, geography[4 * i + 3]) * 0.2);
		}
		return new Snapshot(result);
	}

	/** Exact float state, geography and override envelope survive save/reload; network quantization is separate. */
	public ByteBuffer save() {
		// NBT's byte-buffer codec serializes the backing array, including capacity beyond limit.
		ByteBuffer b = ByteBuffer.allocate(56 + (geography.length + state.length) * 4);
		b.putInt(1).putInt(radius).putInt(rounding).putLong(seed).putLong(age).putInt(remainder)
			.putInt(overrideMode).putInt(overrideTicks).putFloat(clearForce).putFloat(rainForce).putFloat(stormForce).putInt(mapped ? 1 : 0);
		for (float v : geography) b.putFloat(v);
		for (float v : state) b.putFloat(v);
		return b.flip();
	}

	public static WeatherModel load(ByteBuffer input) {
		ByteBuffer b = input.duplicate();
		if (b.remaining() != 56 + COUNT * 9 * 4 || b.getInt() != 1) throw new IllegalArgumentException("Weather save version/length");
		int radius = b.getInt(), rounding = b.getInt();
		if (radius < 15 || radius > 500000 || rounding < 1 || rounding > radius) throw new IllegalArgumentException("Weather shape");
		WeatherModel m = new WeatherModel(radius, rounding, b.getLong());
		m.age = b.getLong(); m.remainder = b.getInt(); m.overrideMode = b.getInt(); m.overrideTicks = b.getInt();
		m.clearForce = b.getFloat(); m.rainForce = b.getFloat(); m.stormForce = b.getFloat(); m.mapped = b.getInt() != 0;
		if (m.age < 0 || m.remainder < 0 || m.remainder >= STEP || m.overrideMode < -1 || m.overrideMode > 2 || m.overrideTicks < 0)
			throw new IllegalArgumentException("Weather clock");
		for (float v : new float[] {m.clearForce, m.rainForce, m.stormForce})
			if (!Float.isFinite(v) || v < 0 || v > 1) throw new IllegalArgumentException("Weather forcing");
		for (int i = 0; i < m.geography.length; i++) {
			float v = b.getFloat();
			if (!Float.isFinite(v) || Math.abs(v) > 10000) throw new IllegalArgumentException("Weather geography");
			m.geography[i] = v;
		}
		for (int i = 0; i < m.state.length; i++) {
			float v = b.getFloat();
			if (!Float.isFinite(v) || v < 0 || v > 1) throw new IllegalArgumentException("Weather state");
			m.state[i] = v;
		}
		return m;
	}
}
