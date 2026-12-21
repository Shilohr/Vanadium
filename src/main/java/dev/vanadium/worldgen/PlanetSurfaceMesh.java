package dev.vanadium.worldgen;

import dev.vanadium.worldgen.PlanetSurface.Key;
import dev.vanadium.worldgen.PlanetSurface.Tile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.*;
import net.minecraft.world.phys.Vec3;
import static dev.vanadium.worldgen.PlanetSurface.*;

/** View selection and crack-free triangulation, independent of either rendering backend. */
public final class PlanetSurfaceMesh {
	private PlanetSurfaceMesh() {}
	public record Selection(List<Key> leaves, List<Key> missing) {}
	public record Built(byte[] vertices, int[] starts, int[] counts, int[] heights, int[] colors,
		List<Tile> tiles, double maximumRadius) {}

	public static Selection select(Map<Key, Tile> tiles, double radius, Vec3 camera, double projection) {
		return select(tiles, radius, camera, projection, List.of());
	}

	public static Selection select(Map<Key, Tile> tiles, double radius, Vec3 camera, double projection, List<Key> previous) {
		Set<Key> refined = new HashSet<>();
		for (Key leaf : previous) for (Key key = leaf; key.level() > 0; ) {
			key = key.parent();
			refined.add(key);
		}
		Map<Key, Double> scores = new HashMap<>();
		Comparator<Key> order = Comparator.<Key>comparingDouble(key -> scores.getOrDefault(key, 0.0)).reversed()
			.thenComparingInt(Key::id);
		PriorityQueue<Key> queue = new PriorityQueue<>(order);
		Set<Key> leaves = new HashSet<>();
		List<Key> missing = new ArrayList<>();
		for (int face = 0; face < 6; face++) {
			Key root = new Key(face, 0, 0, 0);
			if (!tiles.containsKey(root)) return new Selection(List.of(), List.of(root));
			scores.put(root, score(root, tiles.get(root), radius, camera, projection) * (refined.contains(root) ? 1.25 : 1));
			queue.add(root);
			leaves.add(root);
		}
		while (!queue.isEmpty() && leaves.size() + 3 <= MAX_LEAVES) {
			Key key = queue.remove();
			if (scores.get(key) < 1 || key.level() >= maxLevel(radius)) continue;
			boolean ready = true;
			for (int i = 0; i < 4; i++) if (!tiles.containsKey(key.child(i))) {
				ready = false;
				if (missing.size() < 64) missing.add(key.child(i));
			}
			if (!ready) continue;
			leaves.remove(key);
			for (int i = 0; i < 4; i++) {
				Key child = key.child(i);
				scores.put(child, score(child, tiles.get(child), radius, camera, projection) * (refined.contains(child) ? 1.25 : 1));
				queue.add(child);
				leaves.add(child);
			}
		}
		return new Selection(leaves.stream().sorted(Comparator.comparingInt(Key::id)).toList(), List.copyOf(missing));
	}

	private static double score(Key key, Tile tile, double radius, Vec3 camera, double projection) {
		double span = 2.0 * radius / (1 << key.level());
		Vec3 center = direction(key.face(), key.u(CELLS / 2), key.v(CELLS / 2)).scale(radius + tile.height(8, 8));
		double distance = Math.max(16, center.distanceTo(camera) - span * 0.6);
		Vec3 normal = direction(key.face(), 0, 0);
		double visible = camera.subtract(center).dot(normal) > -span ? 1 : 0.12;
		// A height range or coastline earns extra detail, within the same global vertex budget.
		boolean water = (tile.at(0, 0).flags() & WATER) != 0, coast = false;
		for (int z = 0; z <= CELLS; z += 4) for (int x = 0; x <= CELLS; x += 4)
			coast |= ((tile.at(x, z).flags() & WATER) != 0) != water;
		double complexity = 1 + Math.min(1, (tile.maximum - tile.minimum) / Math.max(8, span)) + (coast ? 0.35 : 0);
		return span / CELLS * projection / distance / 5 * visible * complexity;
	}

	public static Built build(double radius, List<Tile> source) {
		if (source.isEmpty() || source.size() > MAX_LEAVES) throw new IllegalArgumentException("Surface leaves");
		// The first rows of the shader atlas are also the page table for stitching.
		int[] atlas = new int[ATLAS_WIDTH * ATLAS_HEIGHT];
		for (int i = 0; i < source.size(); i++) {
			Key key = source.get(i).key;
			int size = PAGES >> key.level();
			int encoded = 0xff000000 | (i & 255) << 16 | (i >> 8) << 8 | key.level();
			for (int z = key.z() * size; z < (key.z() + 1) * size; z++)
				Arrays.fill(atlas, z * ATLAS_WIDTH + key.face() * PAGES + key.x() * size,
					z * ATLAS_WIDTH + key.face() * PAGES + (key.x() + 1) * size, encoded);
		}
		for (int i = 0; i < PAGES * ATLAS_WIDTH; i++) if (atlas[i] == 0) throw new IllegalArgumentException("Incomplete surface");
		Map<Key, Tile> stitched = new HashMap<>();
		List<Tile> ordered = source.stream().sorted(Comparator.<Tile>comparingInt(t -> t.key.level()).thenComparingInt(t -> t.key.id())).toList();
		for (Tile tile : ordered) {
			float[] heights = new float[SAMPLES];
			int[] colors = new int[SAMPLES], flags = new int[SAMPLES];
			for (int z = 0; z <= CELLS; z++) for (int x = 0; x <= CELLS; x++) {
				var sample = tile.at(x, z);
				int index = z * NODES + x;
				heights[index] = sample.height(); colors[index] = sample.color(); flags[index] = sample.flags();
				if (x != 0 && x != CELLS && z != 0 && z != CELLS) continue;
				Vec3 d = direction(tile.key.face(), tile.key.u(x), tile.key.v(z));
				// Face coordinates are binary fractions. At cube edges and corners visit every incident face.
				Key owner = tile.key;
				if (Math.abs(d.x) == 1) owner = pageOwner(atlas, source, owner, d.x < 0 ? 1 : 0, d.y, d.z);
				if (Math.abs(d.y) == 1) owner = pageOwner(atlas, source, owner, d.y < 0 ? 3 : 2, d.x, d.z);
				if (Math.abs(d.z) == 1) owner = pageOwner(atlas, source, owner, d.z < 0 ? 5 : 4, d.x, d.y);
				if (owner.equals(tile.key)) continue;
				Tile coarse = stitched.get(owner); // Owners precede dependents in level/id order.
				double u = ((PlanetSurface.u(d, owner.face()) + 1) * 0.5 * (1 << owner.level()) - owner.x()) * CELLS;
				double v = ((PlanetSurface.v(d, owner.face()) + 1) * 0.5 * (1 << owner.level()) - owner.z()) * CELLS;
				heights[index] = (float) (coarse.radial(u, v, radius) - radius);
				var color = coarse.at(Math.clamp((int) Math.round(u), 0, CELLS), Math.clamp((int) Math.round(v), 0, CELLS));
				colors[index] = color.color(); flags[index] = color.flags();
			}
			stitched.put(tile.key, new Tile(tile.key, heights, colors, flags));
		}
		List<Tile> tiles = source.stream().map(t -> stitched.get(t.key)).toList();
		int[] colors = new int[ATLAS_WIDTH * ATLAS_ROWS];
		double maximum = 1;
		for (int i = 0; i < tiles.size(); i++) {
			Tile tile = tiles.get(i);
			maximum = Math.max(maximum, radius + tile.maximum);
			for (int z = 0; z <= CELLS; z++) for (int x = 0; x <= CELLS; x++) {
				int index = (i / SLOTS_PER_ROW * NODES + z) * ATLAS_WIDTH + i % SLOTS_PER_ROW * NODES + x;
				var sample = tile.at(x, z);
				atlas[PAGES * ATLAS_WIDTH + index] = packFloat((float) (radius + sample.height()));
				colors[index] = sample.flags() << 24 | sample.color();
			}
		}
		atlas[HEADER * ATLAS_WIDTH] = packFloat((float) maximum);
		atlas[HEADER * ATLAS_WIDTH + 1] = packFloat((float) radius);
		atlas[HEADER * ATLAS_WIDTH + 2] = packFloat(1);
		ByteBuffer mesh = ByteBuffer.allocate(tiles.size() * CELLS * CELLS * 6 * 16).order(ByteOrder.nativeOrder());
		int[] starts = new int[6], counts = new int[6];
		for (int storage = 0; storage < 6; storage++) {
			starts[storage] = mesh.position() / 16;
			for (Tile tile : tiles) {
				if (STORAGE_FACE[tile.key.face()] != storage) continue;
				boolean reverse = tile.key.face() == 1 || tile.key.face() == 2 || tile.key.face() == 5;
				for (int z = 0; z < CELLS; z++) for (int x = 0; x < CELLS; x++) {
					vertex(mesh, tile, x, z, radius);
					vertex(mesh, tile, x + (reverse ? 0 : 1), z + (reverse ? 1 : 0), radius);
					vertex(mesh, tile, x + (reverse ? 1 : 0), z + (reverse ? 0 : 1), radius);
					vertex(mesh, tile, x + 1, z + 1, radius);
					vertex(mesh, tile, x + (reverse ? 1 : 0), z + (reverse ? 0 : 1), radius);
					vertex(mesh, tile, x + (reverse ? 0 : 1), z + (reverse ? 1 : 0), radius);
				}
			}
			counts[storage] = mesh.position() / 16 - starts[storage];
		}
		return new Built(mesh.array(), starts, counts, atlas, colors, tiles, maximum);
	}

	private static Key pageOwner(int[] pages, List<Tile> source, Key best, int face, double u, double v) {
		// A node exactly on a page boundary belongs to both adjacent pages, otherwise just one.
		double x = (u + 1) * (PAGES / 2.0), z = (v + 1) * (PAGES / 2.0);
		int x0 = Math.max(0, (int) Math.ceil(x) - 1), x1 = Math.min(PAGES - 1, (int) x);
		int z0 = Math.max(0, (int) Math.ceil(z) - 1), z1 = Math.min(PAGES - 1, (int) z);
		for (int row = z0; row <= z1; row++) for (int col = x0; col <= x1; col++) {
			int page = pages[row * ATLAS_WIDTH + face * PAGES + col];
			int index = (page >>> 16 & 255) | (page & 0xff00); // Red = low byte, green = high byte.
			Key key = source.get(index).key;
			if (key.level() < best.level() || key.level() == best.level() && key.id() < best.id()) best = key;
		}
		return best;
	}
	private static void vertex(ByteBuffer mesh, Tile tile, int x, int z, double radius) {
		var sample = tile.at(x, z);
		Vec3 p = point(tile.key, x, z, radius, sample.height());
		int rgb = sample.color();
		mesh.putFloat((float) p.x).putFloat((float) p.y).putFloat((float) p.z);
		// Alpha carries land coverage; the fragment shader gets body opacity separately.
		int land = (sample.flags() & WATER) == 0 ? 0xff000000 : 0;
		mesh.putInt(land | (rgb & 255) << 16 | rgb & 0xff00 | rgb >> 16 & 255);
	}
}
