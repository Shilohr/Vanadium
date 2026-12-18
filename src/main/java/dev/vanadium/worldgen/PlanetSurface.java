package dev.vanadium.worldgen;

import dev.vanadium.cube.SeamLayout;
import java.nio.ByteBuffer;
import net.minecraft.world.phys.Vec3;

/** Versioned, bounded tiles of a radial cube surface. Heights are measured along the dominant cube axis. */
public final class PlanetSurface {
	public static final int CELLS = 16, NODES = CELLS + 1, SAMPLES = NODES * NODES;
	public static final int TILE_BYTES = SAMPLES * 8;
	public static final int MAX_LEVEL = 8, MAX_TILES = 768, MAX_LEAVES = 240;
	public static final int PAGES = 1 << MAX_LEVEL, ATLAS_WIDTH = 6 * PAGES;
	public static final int SLOTS_PER_ROW = ATLAS_WIDTH / NODES;
	public static final int ATLAS_ROWS = (MAX_LEAVES + SLOTS_PER_ROW - 1) / SLOTS_PER_ROW * NODES;
	public static final int HEADER = PAGES + ATLAS_ROWS, ATLAS_HEIGHT = HEADER + 1;
	public static final int EXACT = 1, WATER = 2, COLD = 4;
	public static final int[] STORAGE_FACE = {1, 3, 0, 2, 4, 5};

	private PlanetSurface() {}

	public record Key(int face, int level, int x, int z) {
		public Key {
			if (face < 0 || face >= 6 || level < 0 || level > MAX_LEVEL
				|| x < 0 || z < 0 || x >= 1 << level || z >= 1 << level) throw new IllegalArgumentException("Surface tile");
		}
		public int id() { return face << 24 | level << 20 | x << 10 | z; }
		public static Key of(int id) {
			Key key = new Key(id >>> 24, id >>> 20 & 15, id >>> 10 & 1023, id & 1023);
			if (key.id() != id) throw new IllegalArgumentException("Surface tile encoding");
			return key;
		}
		public Key child(int index) { return new Key(face, level + 1, x * 2 + (index & 1), z * 2 + (index >> 1)); }
		public Key parent() { return new Key(face, level - 1, x / 2, z / 2); }
		public double u(double node) { return 2 * (x + node / CELLS) / (1 << level) - 1; }
		public double v(double node) { return 2 * (z + node / CELLS) / (1 << level) - 1; }
	}

	public record Sample(float height, int color, int flags) {}

	public static final class Tile {
		public final Key key;
		private final float[] heights;
		private final int[] colors, flags;
		public final float minimum, maximum;

		public Tile(Key key, float[] heights, int[] colors, int[] flags) {
			if (heights.length != SAMPLES || colors.length != SAMPLES || flags.length != SAMPLES)
				throw new IllegalArgumentException("Surface tile length");
			this.key = key;
			this.heights = heights.clone();
			this.colors = colors.clone();
			this.flags = flags.clone();
			float low = Float.POSITIVE_INFINITY, high = Float.NEGATIVE_INFINITY;
			for (float h : heights) {
				if (!Float.isFinite(h) || Math.abs(h) > 2_000_000) throw new IllegalArgumentException("Surface height");
				low = Math.min(low, h);
				high = Math.max(high, h);
			}
			minimum = low;
			maximum = high;
		}
		public Sample at(int u, int v) {
			int i = v * NODES + u;
			return new Sample(heights[i], colors[i], flags[i]);
		}
		public float height(double u, double v) {
			int x = Math.clamp((int) Math.floor(u), 0, CELLS - 1), z = Math.clamp((int) Math.floor(v), 0, CELLS - 1);
			double a = Math.clamp(u - x, 0, 1), b = Math.clamp(v - z, 0, 1);
			float h00 = at(x, z).height, h10 = at(x + 1, z).height;
			float h01 = at(x, z + 1).height, h11 = at(x + 1, z + 1).height;
			return (float) (a + b <= 1 ? h00 + a * (h10 - h00) + b * (h01 - h00)
				: h11 + (1 - a) * (h01 - h11) + (1 - b) * (h10 - h11));
		}
		/** Perspective-correct radial interpolation: the reciprocal distance to a triangle plane is affine. */
		public double radial(double u, double v, double radius) {
			int x = Math.clamp((int) Math.floor(u), 0, CELLS - 1), z = Math.clamp((int) Math.floor(v), 0, CELLS - 1);
			double a = Math.clamp(u - x, 0, 1), b = Math.clamp(v - z, 0, 1);
			double h00 = 1 / (radius + at(x, z).height), h10 = 1 / (radius + at(x + 1, z).height);
			double h01 = 1 / (radius + at(x, z + 1).height), h11 = 1 / (radius + at(x + 1, z + 1).height);
			return 1 / (a + b <= 1 ? h00 + a * (h10 - h00) + b * (h01 - h00)
				: h11 + (1 - a) * (h01 - h11) + (1 - b) * (h10 - h11));
		}
		public byte[] encode() {
			ByteBuffer bytes = ByteBuffer.allocate(TILE_BYTES);
			for (int i = 0; i < SAMPLES; i++) bytes.putFloat(heights[i]).putInt((flags[i] & 255) << 24 | colors[i] & 0xffffff);
			return bytes.array();
		}
		public static Tile decode(int id, byte[] bytes) {
			if (bytes.length != TILE_BYTES) throw new IllegalArgumentException("Surface tile payload");
			ByteBuffer in = ByteBuffer.wrap(bytes);
			float[] h = new float[SAMPLES];
			int[] c = new int[SAMPLES], f = new int[SAMPLES];
			for (int i = 0; i < SAMPLES; i++) {
				h[i] = in.getFloat();
				int packed = in.getInt();
				c[i] = packed & 0xffffff;
				f[i] = packed >>> 24;
			}
			return new Tile(Key.of(id), h, c, f);
		}
	}

	public static Vec3 direction(int face, double u, double v) {
		return switch (face) {
			case 0 -> new Vec3(1, u, v); case 1 -> new Vec3(-1, u, v);
			case 2 -> new Vec3(u, 1, v); case 3 -> new Vec3(u, -1, v);
			case 4 -> new Vec3(u, v, 1); case 5 -> new Vec3(u, v, -1);
			default -> throw new IllegalArgumentException("Surface face");
		};
	}
	public static int face(Vec3 p) {
		double x = Math.abs(p.x), y = Math.abs(p.y), z = Math.abs(p.z);
		return x >= y && x >= z ? p.x < 0 ? 1 : 0 : y >= z ? p.y < 0 ? 3 : 2 : p.z < 0 ? 5 : 4;
	}
	public static double u(Vec3 p, int face) { return (face < 2 ? p.y : p.x) / dominant(p); }
	public static double v(Vec3 p, int face) { return (face < 4 ? p.z : p.y) / dominant(p); }
	public static double dominant(Vec3 p) { return Math.max(Math.abs(p.x), Math.max(Math.abs(p.y), Math.abs(p.z))); }
	public static int maxLevel(double radius) {
		return Math.clamp((int) Math.floor(Math.log(Math.max(1, radius / (double) CELLS)) / Math.log(2)), 0, MAX_LEVEL);
	}
	/** Lossless RGBA8 encoding, also used for atlas metadata. */
	public static int packFloat(float value) {
		int bits = Float.floatToIntBits(value);
		return bits & 0xff000000 | (bits & 255) << 16 | bits & 0xff00 | bits >>> 16 & 255;
	}
	public static Vec3 point(Key key, int x, int z, double radius, double height) {
		return direction(key.face, key.u(x), key.v(z)).scale(radius + height);
	}
	public static Vec3 localDirection(SeamLayout layout, Vec3 direction) {
		int[] m = layout.rotation(STORAGE_FACE[face(direction)]);
		return new Vec3(m[0] * direction.x + m[3] * direction.y + m[6] * direction.z,
			m[1] * direction.x + m[4] * direction.y + m[7] * direction.z,
			m[2] * direction.x + m[5] * direction.y + m[8] * direction.z);
	}
}
