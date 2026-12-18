package dev.vanadium.terrain;

import dev.vanadium.terrain.TerrainAddress.Cell;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

import java.util.ArrayList;
import java.util.List;

/**
 * One ordinary-height dimension holds the disjoint pages centred in a 1024³ body-local box.
 * Publishing the whole bank before opening its level means even vanilla's generation halo
 * cannot create an empty chunk in a slot that will later be assigned to material.
 */
public record TerrainBank(String terrain, Cell box) {
	public static final TerrainPages GRID = new TerrainPages(512, 128);
	public static final int MARGIN = 80;
	private static final int SPAN = 1024;

	public static TerrainBank containing(String terrain, TerrainPages.Key key) {
		var middle = GRID.local(key, new BlockPos(GRID.width() / 2, GRID.height() / 2, GRID.width() / 2));
		return new TerrainBank(terrain, new Cell(boxOf(middle.x()), boxOf(middle.y()), boxOf(middle.z())));
	}

	private static long boxOf(long coordinate) {
		return Math.floorDiv(Math.addExact(coordinate, SPAN / 2), SPAN);
	}

	public ResourceKey<Level> dimension() {
		return ResourceKey.create(Registries.DIMENSION, Identifier.fromNamespaceAndPath("vanadium_worlds",
			"terrain_pages/" + terrain + "/" + box.x() + "_" + box.y() + "_" + box.z()));
	}

	/** All slots are immutable; only vanilla chunk tickets determine which of them is generated or resident. */
	public List<TerrainResolver.Page> pages(TerrainResolver.Legacy legacy) {
		var low = new Cell(Math.multiplyExact(box.x(), SPAN), Math.multiplyExact(box.y(), SPAN),
			Math.multiplyExact(box.z(), SPAN)).offset(-SPAN / 2, -SPAN / 2, -SPAN / 2);
		var high = low.offset(SPAN - 1, SPAN - 1, SPAN - 1);
		var container = new TerrainResolver.Container(dimension(), legacy.container().minY(), legacy.container().maxY());
		var pages = new ArrayList<TerrainResolver.Page>();
		for (var face : TerrainFace.values()) {
			var a = face.fromLocal(low);
			var b = face.fromLocal(high);
			long u0 = firstCenter(a.x(), b.x(), GRID.width());
			long h0 = firstCenter(a.y(), b.y(), GRID.height());
			long v0 = firstCenter(a.z(), b.z(), GRID.width());
			for (int u = 0; u < SPAN / GRID.width(); u++) for (int v = 0; v < SPAN / GRID.width(); v++) {
				for (int h = 0; h < SPAN / GRID.height(); h++) {
					var key = new TerrainPages.Key(face, u0 + u, h0 + h, v0 + v);
					if (!hasNewCells(key, legacy)) continue;
					// Margin and domain are chunk aligned. Two adjacent slots have disjoint margins.
					int x = (u + h * (SPAN / GRID.width())) * SPAN;
					int z = (v + face.ordinal() * (SPAN / GRID.width())) * SPAN;
					int y = Math.floorDiv(container.minY() + container.maxY() + 1 - GRID.height(), 32) * 16;
					pages.add(new TerrainResolver.Page(container, new TerrainPagePlacement(GRID, key, new BlockPos(x, y, z))));
				}
			}
		}
		return List.copyOf(pages);
	}

	private static long firstCenter(long a, long b, int size) {
		return Math.ceilDiv(Math.subtractExact(Math.min(a, b), size / 2), size);
	}

	private static boolean hasNewCells(TerrainPages.Key key, TerrainResolver.Legacy legacy) {
		var face = key.face();
		var lo = face.fromLocal(GRID.local(key, BlockPos.ZERO));
		var hi = lo.offset(GRID.width() - 1, GRID.height() - 1, GRID.width() - 1);
		if (TerrainFace.owner(face.toLocal(new Cell(Math.clamp(0L, lo.x(), hi.x()), hi.y(),
			Math.clamp(0L, lo.z(), hi.z())))) != face || hi.y() < 0) return false;
		long half = legacy.layout().spacing() / 2;
		long center = legacy.layout().centerY();
		return lo.x() < -half || hi.x() >= half || lo.z() <= -half || hi.z() >= half
			|| lo.y() + center < legacy.container().minY() || hi.y() + center > legacy.container().maxY();
	}
}
