package dev.vanadium.terrain;

import dev.vanadium.terrain.TerrainAddress.Cell;
import net.minecraft.world.phys.Vec3;

/** Signed integer rotations, in the legacy face order. Names, rather than ordinals, identify faces. */
public enum TerrainFace {
	UP, EAST, DOWN, WEST, SOUTH, NORTH;

	/** Face-frame (u, height, v) to body-local cell. No rounding or rescaling occurs. */
	public Cell toLocal(Cell face) {
		long u = face.x(), h = face.y(), v = face.z();
		return switch (this) {
			case UP -> new Cell(u, h, v);
			case EAST -> new Cell(h, -u, v);
			case DOWN -> new Cell(-u, -h, v);
			case WEST -> new Cell(-h, u, v);
			case SOUTH -> new Cell(u, -v, h);
			case NORTH -> new Cell(u, v, -h);
		};
	}

	public Cell fromLocal(Cell local) {
		long x = local.x(), y = local.y(), z = local.z();
		return switch (this) {
			case UP -> local;
			case EAST -> new Cell(-y, x, z);
			case DOWN -> new Cell(-x, -y, z);
			case WEST -> new Cell(y, -x, z);
			case SOUTH -> new Cell(x, z, -y);
			case NORTH -> new Cell(x, -z, y);
		};
	}

	/** Rotates a displacement, without adding a cell centre or a storage origin. */
	public Vec3 toLocal(Vec3 face) {
		double u = face.x, h = face.y, v = face.z;
		return switch (this) {
			case UP -> face;
			case EAST -> new Vec3(h, -u, v);
			case DOWN -> new Vec3(-u, -h, v);
			case WEST -> new Vec3(-h, u, v);
			case SOUTH -> new Vec3(u, -v, h);
			case NORTH -> new Vec3(u, v, -h);
		};
	}

	public Vec3 fromLocal(Vec3 local) {
		double x = local.x, y = local.y, z = local.z;
		return switch (this) {
			case UP -> local;
			case EAST -> new Vec3(-y, x, z);
			case DOWN -> new Vec3(-x, -y, z);
			case WEST -> new Vec3(y, -x, z);
			case SOUTH -> new Vec3(x, z, -y);
			case NORTH -> new Vec3(x, -z, y);
		};
	}

	/** Exactly one owner, including the origin, all edges and all corners: Y before X before Z. */
	public static TerrainFace owner(Cell cell) {
		long x = Math.abs(cell.x()), y = Math.abs(cell.y()), z = Math.abs(cell.z());
		if (y >= x && y >= z) return cell.y() >= 0 ? UP : DOWN;
		if (x >= z) return cell.x() > 0 ? EAST : WEST;
		return cell.z() > 0 ? SOUTH : NORTH;
	}
}
