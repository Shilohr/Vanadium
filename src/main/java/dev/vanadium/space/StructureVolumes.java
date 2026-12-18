package dev.vanadium.space;

import dev.vanadium.terrain.TerrainFrame;
import dev.vanadium.terrain.TerrainResolver;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.function.Predicate;

/** Exact rectangular cover for piece lookup. Neither a fracture plane nor a face diagonal is a box. */
public final class StructureVolumes {
	static final int ABSENT = -1;
	private static final int MIXED = -2;
	interface Cells { int faceAt(int x, int y, int z); }
	interface Boxes { void accept(int face, BoundingBox bounds); }

	private StructureVolumes() {}

	/**
	 * Project a placed piece from one source chart. Only cells visible through the original
	 * chunk references participate. A missing binding is a conversion error, not empty terrain.
	 */
	public static List<TerrainResolver.Slice> project(BoundingBox bounds, TerrainFrame source, TerrainResolver target,
			Predicate<BlockPos> referenced) {
		var frames = new ArrayList<TerrainResolver.Frame>();
		var indices = new HashMap<TerrainResolver.Frame, Integer>();
		var result = new ArrayList<TerrainResolver.Slice>();
		partition(bounds, (x, y, z) -> {
			var pos = new BlockPos(x, y, z);
			if (!referenced.test(pos)) return ABSENT;
			var cell = source.local(pos);
			var frame = target.owner(cell);
			if (frame == null) throw new IllegalStateException("No terrain binding for structure cell " + cell);
			return indices.computeIfAbsent(frame, key -> {
				frames.add(key);
				return frames.size() - 1;
			});
		}, (index, box) -> {
			var frame = frames.get(index);
			result.add(new TerrainResolver.Slice(frame, source.boundsTo(frame.coordinates(), box)));
		});
		return List.copyOf(result);
	}

	static void partition(BoundingBox bounds, Cells cells, Boxes boxes) {
		int face = partition(bounds.minX(), bounds.minY(), bounds.minZ(), bounds.maxX(), bounds.maxY(), bounds.maxZ(), cells, boxes);
		if (face >= 0) boxes.accept(face, bounds);
	}

	private static int partition(int x, int y, int z, int maxX, int maxY, int maxZ, Cells cells, Boxes boxes) {
		int dx = maxX - x, dy = maxY - y, dz = maxZ - z;
		if ((dx | dy | dz) == 0) return cells.faceAt(x, y, z);
		int endX = maxX, endY = maxY, endZ = maxZ;
		int nextX = x, nextY = y, nextZ = z;
		if (dx >= dy && dx >= dz) { endX = x + dx / 2; nextX = endX + 1; }
		else if (dy >= dz) { endY = y + dy / 2; nextY = endY + 1; }
		else { endZ = z + dz / 2; nextZ = endZ + 1; }
		int a = partition(x, y, z, endX, endY, endZ, cells, boxes);
		int b = partition(nextX, nextY, nextZ, maxX, maxY, maxZ, cells, boxes);
		if (a == b) return a;
		if (a >= 0) boxes.accept(a, new BoundingBox(x, y, z, endX, endY, endZ));
		if (b >= 0) boxes.accept(b, new BoundingBox(nextX, nextY, nextZ, maxX, maxY, maxZ));
		return MIXED;
	}

	static BoundingBox intersection(BoundingBox a, BoundingBox b) {
		if (!a.intersects(b)) return null;
		return new BoundingBox(Math.max(a.minX(), b.minX()), Math.max(a.minY(), b.minY()), Math.max(a.minZ(), b.minZ()),
			Math.min(a.maxX(), b.maxX()), Math.min(a.maxY(), b.maxY()), Math.min(a.maxZ(), b.maxZ()));
	}

	static BlockPos min(BoundingBox box) { return new BlockPos(box.minX(), box.minY(), box.minZ()); }
	static BlockPos max(BoundingBox box) { return new BlockPos(box.maxX(), box.maxY(), box.maxZ()); }
}
