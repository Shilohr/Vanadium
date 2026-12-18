package dev.vanadium.space;

import dev.vanadium.cube.SeamLayout;
import dev.vanadium.terrain.TerrainAddress.Cell;
import dev.vanadium.terrain.TerrainFace;
import dev.vanadium.terrain.TerrainFrame;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.entity.StructureBlockEntity;
import net.minecraft.world.phys.Vec3;
import java.util.function.UnaryOperator;

/** Geometry stored in a block entity's frame, as distinct from a link to another block. */
public final class TerrainBlockGeometry {
	public static final String EXTENDED_OFFSET = "vanadium:extended_structure_offset";
	public static final int MAX_ROTATED_OFFSET = StructureBlockEntity.MAX_OFFSET_PER_AXIS + StructureBlockEntity.MAX_SIZE_PER_AXIS - 1;
	private static final TerrainFace[] FACES = TerrainFace.values();
	private static final Cell ORIGIN = new Cell(0, 0, 0);

	private TerrainBlockGeometry() {}

	static CompoundTag inherit(CompoundTag data, SeamLayout source, int from, SeamLayout target, int to, Vec3 offset) {
		return remap(data, FACES[from], FACES[to], point -> {
			var block = BlockPos.containing(point);
			int region = source.regionAt(block.getX(), block.getZ());
			if (region < 0) return point;
			var frame = new TerrainFrame(region == SeamLayout.SPACE ? TerrainFace.UP : FACES[region], ORIGIN,
				new BlockPos(source.offsetX(region), source.centerY, 0));
			var destination = new TerrainFrame(FACES[to], new Cell((long) offset.x, (long) offset.y, (long) offset.z),
				new BlockPos(target.offsetX(to), target.centerY, 0));
			return frame.pointTo(destination, point);
		});
	}

	/** The stored emission is already in the listener's chart; the emitting block may no longer exist. */
	public static CompoundTag remap(CompoundTag data, TerrainFrame listener, TerrainFrame destination) {
		return remap(data, listener.face(), destination.face(), point -> listener.pointTo(destination, point));
	}

	private static CompoundTag remap(CompoundTag data, TerrainFace from, TerrainFace to, UnaryOperator<Vec3> point) {
		return switch (data.getStringOr("id", "")) {
			case "minecraft:sculk_sensor", "minecraft:calibrated_sculk_sensor", "minecraft:sculk_shrieker" ->
				vibrations(data, point);
			case "minecraft:structure_block" -> from == to ? data : selection(data, from, to);
			default -> data;
		};
	}

	private static CompoundTag vibrations(CompoundTag data, UnaryOperator<Vec3> point) {
		var original = data.getCompoundOrEmpty("listener");
		if (!original.contains("event") && !original.getCompoundOrEmpty("selector").contains("event")) return data;
		var copy = data.copy();
		var listener = copy.getCompoundOrEmpty("listener");
		moveEmission(listener.getCompoundOrEmpty("event"), point);
		moveEmission(listener.getCompoundOrEmpty("selector").getCompoundOrEmpty("event"), point);
		return copy;
	}

	private static void moveEmission(CompoundTag event, UnaryOperator<Vec3> transform) {
		event.read("pos", Vec3.CODEC).ifPresent(position -> {
			var moved = transform.apply(position);
			if (!position.equals(moved)) event.store("pos", Vec3.CODEC, moved);
		});
	}

	static CompoundTag selection(CompoundTag data, TerrainFace from, TerrainFace to) {
		var copy = data.copy();
		int limit = data.getBooleanOr(EXTENDED_OFFSET, false) ? MAX_ROTATED_OFFSET : StructureBlockEntity.MAX_OFFSET_PER_AXIS;
		var offset = new Cell(Math.clamp(data.getIntOr("posX", 0), -limit, limit),
			Math.clamp(data.getIntOr("posY", 1), -limit, limit), Math.clamp(data.getIntOr("posZ", 0), -limit, limit));
		var first = to.fromLocal(from.toLocal(offset));
		if ("SAVE".equals(data.getStringOr("mode", ""))) {
			var size = new Cell(size(data, "sizeX"), size(data, "sizeY"), size(data, "sizeZ"));
			// SAVE uses an inclusive lower corner, even when the new basis reverses an axis.
			var last = to.fromLocal(from.toLocal(offset.offset(Math.max(0, size.x() - 1),
				Math.max(0, size.y() - 1), Math.max(0, size.z() - 1))));
			first = new Cell(Math.min(first.x(), last.x()), Math.min(first.y(), last.y()), Math.min(first.z(), last.z()));
			var turned = to.fromLocal(from.toLocal(size));
			copy.putInt("sizeX", (int) Math.abs(turned.x()));
			copy.putInt("sizeY", (int) Math.abs(turned.y()));
			copy.putInt("sizeZ", (int) Math.abs(turned.z()));
		}
		// LOAD's offset is its insertion point; its size, mirror and rotation describe the named template.
		copy.putInt("posX", (int) first.x());
		copy.putInt("posY", (int) first.y());
		copy.putInt("posZ", (int) first.z());
		if (extended((int) first.x(), (int) first.y(), (int) first.z())) copy.putBoolean(EXTENDED_OFFSET, true);
		else copy.remove(EXTENDED_OFFSET);
		return copy;
	}

	private static int size(CompoundTag data, String field) {
		return Math.clamp(data.getIntOr(field, 0), 0, StructureBlockEntity.MAX_SIZE_PER_AXIS);
	}

	public static boolean extended(int x, int y, int z) {
		int limit = StructureBlockEntity.MAX_OFFSET_PER_AXIS;
		return x < -limit || x > limit || y < -limit || y > limit || z < -limit || z > limit;
	}
}
