package dev.vanadium.terrain;

import dev.vanadium.terrain.TerrainAddress.Cell;
import net.minecraft.core.BlockPos;

import java.util.Objects;

/**
 * A page's runtime block coordinates. Placement is distinct from voxel identity and logical page
 * addressing. The enclosing container must also supply its actual build height and world border.
 */
public record TerrainPagePlacement(TerrainPages grid, TerrainPages.Key page, BlockPos origin) {
	private static final int HORIZONTAL_LIMIT = 30_000_000;

	public TerrainPagePlacement {
		Objects.requireNonNull(grid);
		Objects.requireNonNull(page);
		origin = origin.immutable();
		if (origin.getX() < -HORIZONTAL_LIMIT || (long) origin.getX() + grid.width() > HORIZONTAL_LIMIT
			|| origin.getZ() < -HORIZONTAL_LIMIT || (long) origin.getZ() + grid.width() > HORIZONTAL_LIMIT
			|| origin.getY() < -2032 || (long) origin.getY() + grid.height() > 2032)
			throw new IllegalArgumentException("Page placement exceeds Minecraft's coordinate range");
	}

	public BlockPos storage(Cell local) {
		var located = grid.locate(local);
		if (!located.page().equals(page)) throw new IllegalArgumentException("Cell belongs to another page");
		return origin.offset(located.position());
	}

	public TerrainFrame frame() {
		return new TerrainFrame(page.face(), grid.local(page, BlockPos.ZERO), origin);
	}

	/** Neighbor aliases may lie outside this page; route the returned cell through grid.locate. */
	public Cell local(BlockPos storage) {
		return grid.local(page, new BlockPos(Math.subtractExact(storage.getX(), origin.getX()),
			Math.subtractExact(storage.getY(), origin.getY()), Math.subtractExact(storage.getZ(), origin.getZ())));
	}
}
