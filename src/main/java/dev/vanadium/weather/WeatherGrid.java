package dev.vanadium.weather;

import dev.vanadium.worldgen.PlanetSurface;
import net.minecraft.world.phys.Vec3;

/**
 * A small, world-wide vertex grid, with identical copies of shared edge/corner vertices.
 * Bilinear sampling therefore has no face discontinuity. No loaded chunks or observer state enter this grid.
 */
public final class WeatherGrid {
	public static final int CELLS = 24, SIDE = CELLS + 1, COUNT = 6 * SIDE * SIDE;
	public static final int CHANNELS = 8, PACKET_BYTES = COUNT * CHANNELS;
	public static final Vec3 AXIS = new Vec3(1, 1, 1).normalize();
	public static final Vec3[] DIRECTIONS = new Vec3[COUNT];
	static {
		for (int f = 0; f < 6; f++) for (int z = 0; z < SIDE; z++) for (int x = 0; x < SIDE; x++)
			DIRECTIONS[index(f, x, z)] = PlanetSurface.direction(f, 2.0 * x / CELLS - 1, 2.0 * z / CELLS - 1);
	}

	private WeatherGrid() {}
	public static int index(int face, int x, int z) { return (face * SIDE + z) * SIDE + x; }

	public record Sample(float low, float middle, float high, float rain, float storm, float humidity, float temperature, float uplift) {
		public static final Sample CLEAR = new Sample(0, 0, 0, 0, 0, 0.4F, 0.5F, 0);
	}

	public static final class Snapshot {
		public final float[] values;
		public Snapshot(float[] values) {
			if (values.length != COUNT * CHANNELS) throw new IllegalArgumentException("Weather grid length");
			this.values = values.clone();
			for (float v : values) if (!Float.isFinite(v) || v < 0 || v > 1) throw new IllegalArgumentException("Weather value");
		}
		public Sample sample(Vec3 p) {
			Address a = address(p);
			return new Sample(at(a, 0), at(a, 1), at(a, 2), at(a, 3), at(a, 4), at(a, 5), at(a, 6), at(a, 7));
		}
		private float at(Address a, int channel) { return a.sample(values, CHANNELS, channel); }
		public byte[] encode() {
			byte[] data = new byte[PACKET_BYTES];
			for (int i = 0; i < data.length; i++) data[i] = (byte) Math.round(values[i] * 255);
			return data;
		}
		public static Snapshot decode(byte[] bytes) {
			if (bytes.length != PACKET_BYTES) throw new IllegalArgumentException("Weather payload length");
			float[] data = new float[bytes.length];
			for (int i = 0; i < data.length; i++) data[i] = Byte.toUnsignedInt(bytes[i]) / 255F;
			return new Snapshot(data);
		}
		public static Snapshot mix(Snapshot a, Snapshot b, float t) {
			float[] data = new float[PACKET_BYTES];
			for (int i = 0; i < data.length; i++) data[i] = a.values[i] + t * (b.values[i] - a.values[i]);
			return new Snapshot(data);
		}
	}

	public record Address(int i, float x, float z) {
		public float sample(float[] data, int stride, int channel) {
			int p = i * stride + channel;
			float a = data[p] + x * (data[p + stride] - data[p]);
			p += SIDE * stride;
			float b = data[p] + x * (data[p + stride] - data[p]);
			return a + z * (b - a);
		}
	}

	public static Address address(Vec3 p) {
		if (p.lengthSqr() < 1e-16) p = new Vec3(0, 1, 0);
		int face = PlanetSurface.face(p);
		double u = (PlanetSurface.u(p, face) + 1) * 0.5 * CELLS;
		double v = (PlanetSurface.v(p, face) + 1) * 0.5 * CELLS;
		int x = Math.clamp((int) Math.floor(u), 0, CELLS - 1), z = Math.clamp((int) Math.floor(v), 0, CELLS - 1);
		return new Address(index(face, x, z), (float) Math.clamp(u - x, 0, 1), (float) Math.clamp(v - z, 0, 1));
	}

	public static Vec3 normal(Vec3 p, double core) {
		Vec3 n = p.subtract(Math.clamp(p.x, -core, core), Math.clamp(p.y, -core, core), Math.clamp(p.z, -core, core));
		if (n.lengthSqr() > 1e-16) return n.normalize();
		int f = PlanetSurface.face(p);
		return f < 2 ? new Vec3(f == 0 ? 1 : -1, 0, 0) : f < 4 ? new Vec3(0, f == 2 ? 1 : -1, 0) : new Vec3(0, 0, f == 4 ? 1 : -1);
	}

	public static double altitude(Vec3 p, double radius, double rounding) {
		double c = radius - rounding, x = Math.abs(p.x) - c, y = Math.abs(p.y) - c, z = Math.abs(p.z) - c;
		return Math.sqrt(sq(Math.max(x, 0)) + sq(Math.max(y, 0)) + sq(Math.max(z, 0)))
			+ Math.min(Math.max(x, Math.max(y, z)), 0) - rounding;
	}

	/** Follow the same rounded-surface normal as the precipitation columns, independent of sample altitude. */
	public static Vec3 foot(Vec3 p, double radius, double rounding) {
		return p.subtract(normal(p, radius - rounding).scale(altitude(p, radius, rounding)));
	}

	public static Vec3 surface(Vec3 direction, double radius, double rounding) {
		Vec3 d = direction.normalize();
		double lo = radius, hi = Math.sqrt(3) * radius;
		for (int i = 0; i < 24; i++) {
			double mid = (lo + hi) * 0.5;
			if (altitude(d.scale(mid), radius, rounding) > 0) hi = mid; else lo = mid;
		}
		return d.scale((lo + hi) * 0.5);
	}

	public static float clamp(double x) { return (float) Math.clamp(x, 0, 1); }
	public static float smooth(double a, double b, double x) { double t = clamp((x - a) / (b - a)); return (float) (t * t * (3 - 2 * t)); }
	private static double sq(double x) { return x * x; }

	/** Smooth seeded 3-D value noise: one field in body coordinates, including negative coordinates and all seams. */
	public static double noise(Vec3 p, long seed) {
		int x = (int) Math.floor(p.x), y = (int) Math.floor(p.y), z = (int) Math.floor(p.z);
		double u = smooth(0, 1, p.x - x), v = smooth(0, 1, p.y - y), w = smooth(0, 1, p.z - z), result = 0;
		for (int dz = 0; dz < 2; dz++) for (int dy = 0; dy < 2; dy++) for (int dx = 0; dx < 2; dx++) {
			long h = seed ^ (x + dx) * 0x632be59bd9b4e019L ^ (y + dy) * 0x9e3779b97f4a7c15L ^ (z + dz) * 0x85157af5L;
			h = (h ^ h >>> 30) * 0xbf58476d1ce4e5b9L; h = (h ^ h >>> 27) * 0x94d049bb133111ebL; h ^= h >>> 31;
			result += (h >>> 11) * 0x1.0p-53 * (dx == 0 ? 1 - u : u) * (dy == 0 ? 1 - v : v) * (dz == 0 ? 1 - w : w);
		}
		return result;
	}
}
