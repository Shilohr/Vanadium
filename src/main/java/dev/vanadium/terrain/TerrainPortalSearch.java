package dev.vanadium.terrain;

import dev.vanadium.terrain.TerrainAddress.Cell;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.entity.ai.village.poi.PoiTypes;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.NetherPortalBlock;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Optional;

/** Search existing portal POIs in body space, reading only intersecting page chunks. */
public final class TerrainPortalSearch {
	private TerrainPortalSearch() {}

	private record Candidate(GlobalPos stored, Cell upright, BigInteger distance) {}

	public static Optional<GlobalPos> existing(MinecraftServer server, TerrainResolver terrain, TerrainFace up,
			Cell target, int radius) {
		var candidates = new ArrayList<Candidate>();
		var center = up.fromLocal(target);
		for (var slice : terrain.pageColumn(up, target, radius)) {
			var dimension = slice.frame().container().dimension();
			var level = server.getLevel(dimension);
			if (level == null) throw new IllegalStateException("Portal search requires its bound container: " + dimension);
			var points = level.getPoiManager();
			var box = slice.blocks();
			for (int x = box.minX() >> 4; x <= box.maxX() >> 4; x++) {
				for (int z = box.minZ() >> 4; z <= box.maxZ() >> 4; z++) {
					var chunk = new ChunkPos(x, z);
					points.ensureLoadedAndValid(level, new BlockPos(chunk.getMiddleBlockX(), box.minY(), chunk.getMiddleBlockZ()), 0);
					points.getInChunk(type -> type.is(PoiTypes.NETHER_PORTAL), chunk, PoiManager.Occupancy.ANY).forEach(record -> {
						var pos = record.getPos();
						if (!box.isInside(pos) || !level.getWorldBorder().isWithinBounds(pos)) return;
						var stored = GlobalPos.of(dimension, pos);
						var route = terrain.route(stored);
						if (route == null || route.owner() != slice.frame()) return;
						var cell = up.fromLocal(route.cell());
						var distance = square(cell.x(), center.x()).add(square(cell.y(), center.y())).add(square(cell.z(), center.z()));
						candidates.add(new Candidate(stored, cell, distance));
					});
				}
			}
		}
		// Vanilla uses the lower block for equal distances. Resolve any remaining ties in
		// lattice coordinates so changing slot placement or map order can't change partners.
		candidates.sort(Comparator.comparing(Candidate::distance).thenComparingLong(c -> c.upright.y())
			.thenComparingLong(c -> c.upright.x()).thenComparingLong(c -> c.upright.z()));
		return candidates.stream().map(Candidate::stored)
			.filter(p -> server.getLevel(p.dimension()).getBlockState(p.pos()).hasProperty(NetherPortalBlock.AXIS))
			.findFirst();
	}

	private static BigInteger square(long a, long b) {
		var difference = BigInteger.valueOf(a).subtract(BigInteger.valueOf(b));
		return difference.multiply(difference);
	}
}
