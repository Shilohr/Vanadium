package dev.vanadium.terrain;

import dev.vanadium.terrain.TerrainAddress.Cell;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.Vec2;

import java.util.Objects;

/**
 * A rigid runtime/view frame on one terrain lattice. The centre of {@code origin}'s voxel is
 * {@code anchor} in body-local cells. Neighbor frames can be translated without first converting
 * fractional positions into enormous absolute doubles. Frames alone do not confer voxel ownership.
 */
public record TerrainFrame(TerrainFace face, Cell anchor, BlockPos origin) {
	public TerrainFrame {
		Objects.requireNonNull(face);
		Objects.requireNonNull(anchor);
		origin = origin.immutable();
	}

	public Cell local(BlockPos storage) {
		var offset = face.toLocal(new Cell((long) storage.getX() - origin.getX(),
			(long) storage.getY() - origin.getY(), (long) storage.getZ() - origin.getZ()));
		return anchor.offset(offset.x(), offset.y(), offset.z());
	}

	/** Fractional positions in the physical body's frame, where integer coordinates are block centres. */
	public Vec3 localPoint(Vec3 storage) {
		return face.toLocal(storage.subtract(Vec3.atCenterOf(origin))).add(anchor.x(), anchor.y(), anchor.z());
	}

	public Vec3 storagePoint(Vec3 local) {
		return face.fromLocal(local.subtract(anchor.x(), anchor.y(), anchor.z())).add(Vec3.atCenterOf(origin));
	}

	/** Half-open cells in body axes, including a point exactly on the negative side of a turned voxel. */
	public Cell cellAt(Vec3 point) {
		var block = BlockPos.containing(point);
		var fraction = face.toLocal(point.subtract(Vec3.atCenterOf(block)));
		return local(block).offset(fraction.x == 0.5 ? 1 : 0, fraction.y == 0.5 ? 1 : 0, fraction.z == 0.5 ? 1 : 0);
	}

	public BlockPos storage(Cell local) {
		var offset = face.fromLocal(difference(local, anchor));
		return new BlockPos(Math.toIntExact(Math.addExact(offset.x(), origin.getX())),
			Math.toIntExact(Math.addExact(offset.y(), origin.getY())),
			Math.toIntExact(Math.addExact(offset.z(), origin.getZ())));
	}

	/** Signed axis permutations map an inclusive voxel box exactly by its two opposite corners. */
	public BoundingBox boundsTo(TerrainFrame target, BoundingBox box) {
		var low = new BlockPos(box.minX(), box.minY(), box.minZ());
		var high = new BlockPos(box.maxX(), box.maxY(), box.maxZ());
		return BoundingBox.fromCorners(target.storage(local(low)), target.storage(local(high)));
	}

	public Vec3 pointTo(TerrainFrame target, Vec3 point) {
		var delta = difference(anchor, target.anchor);
		var relative = face.toLocal(point.subtract(Vec3.atCenterOf(origin)));
		return target.face.fromLocal(relative.add(delta.x(), delta.y(), delta.z())).add(Vec3.atCenterOf(target.origin));
	}

	public Vec3 vectorTo(TerrainFrame target, Vec3 vector) {
		return target.face.fromLocal(face.toLocal(vector));
	}

	public Direction directionTo(TerrainFrame target, Direction direction) {
		var turned = vectorTo(target, new Vec3(direction.getStepX(), direction.getStepY(), direction.getStepZ()));
		return Direction.getApproximateNearest(turned.x, turned.y, turned.z);
	}

	/** Minecraft's rotation vector is (pitch, yaw). Retain exact saved angles on a pure translation. */
	public Vec2 lookTo(TerrainFrame target, float yaw, float pitch) {
		if (face == target.face) return new Vec2(pitch, yaw);
		// Repeated page crossings must not accumulate the quantization of Minecraft's sine table.
		double y = Math.toRadians(yaw), p = Math.toRadians(pitch);
		var turned = vectorTo(target, new Vec3(-Math.sin(y) * Math.cos(p), -Math.sin(p), Math.cos(y) * Math.cos(p)));
		return new Vec2((float) Math.toDegrees(Math.atan2(-turned.y, turned.horizontalDistance())),
			(float) Math.toDegrees(Math.atan2(-turned.x, turned.z)));
	}

	private static Cell difference(Cell a, Cell b) {
		return new Cell(Math.subtractExact(a.x(), b.x()), Math.subtractExact(a.y(), b.y()), Math.subtractExact(a.z(), b.z()));
	}
}
