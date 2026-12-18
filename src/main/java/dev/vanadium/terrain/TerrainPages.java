package dev.vanadium.terrain;

import dev.vanadium.terrain.TerrainAddress.Cell;
import net.minecraft.core.BlockPos;

import java.util.Objects;

/**
 * Logical page addressing, independent of where pages are loaded. Horizontal tiles bound runtime
 * X/Z as well as Y; even a very large body needs only small coordinates within a page.
 * This is not a save-format selection: callers explicitly choose the prototype page dimensions.
 */
public record TerrainPages(int width, int height) {
	public TerrainPages {
		if (width < 16 || width > 1_048_576 || width % 16 != 0
			|| height < 16 || height > 4064 || height % 16 != 0)
			throw new IllegalArgumentException("Page dimensions must be bounded multiples of a chunk section");
	}

	public record Key(TerrainFace face, long u, long band, long v) {
		public Key { Objects.requireNonNull(face); }
	}

	public record Block(Key page, BlockPos position) {
		public Block {
			Objects.requireNonNull(page);
			position = position.immutable();
		}
	}

	public Block locate(Cell local) {
		var face = TerrainFace.owner(local);
		var p = face.fromLocal(local);
		return new Block(new Key(face, Math.floorDiv(p.x(), width), Math.floorDiv(p.y(), height), Math.floorDiv(p.z(), width)),
			new BlockPos(Math.floorMod(p.x(), width), Math.floorMod(p.y(), height), Math.floorMod(p.z(), width)));
	}

	/** Also accepts out-of-page neighbor positions, before routing them to their canonical owner. */
	public Cell local(Key page, BlockPos position) {
		return page.face().toLocal(new Cell(
			Math.addExact(Math.multiplyExact(page.u(), width), position.getX()),
			Math.addExact(Math.multiplyExact(page.band(), height), position.getY()),
			Math.addExact(Math.multiplyExact(page.v(), width), position.getZ())));
	}

	public Block owner(Key page, BlockPos position) {
		return locate(local(page, position));
	}

	public boolean owns(Key page, BlockPos position) {
		return position.getX() >= 0 && position.getX() < width
			&& position.getY() >= 0 && position.getY() < height
			&& position.getZ() >= 0 && position.getZ() < width
			&& TerrainFace.owner(local(page, position)) == page.face();
	}
}
