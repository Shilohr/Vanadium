package dev.vanadium.space;

import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

import java.util.function.UnaryOperator;

/** Remap typed endpoints using their own source addresses. Keep a vanilla local link whenever possible. */
public final class TerrainBlockReferences {
	public static final String REMOTE_FLOWER = "vanadium:remote_flower";
	public static final String REMOTE_HIVE = "vanadium:remote_hive";
	public static final String REMOTE_EXIT = "vanadium:remote_exit";

	private TerrainBlockReferences() {}

	public static CompoundTag inherit(CompoundTag original, ResourceKey<Level> source, ResourceKey<Level> target,
			UnaryOperator<GlobalPos> resolve) {
		return switch (original.getStringOr("id", "")) {
			case "minecraft:end_gateway" -> {
				var copy = original.copy();
				move(copy, "exit_portal", REMOTE_EXIT, source, target, resolve);
				yield copy;
			}
			case "minecraft:beehive" -> {
				var copy = original.copy();
				move(copy, "flower_pos", REMOTE_FLOWER, source, target, resolve);
				for (var tag : copy.getListOrEmpty("bees")) {
					if (!(tag instanceof CompoundTag occupant)) continue;
					occupant.getCompound("entity_data").ifPresent(entity -> moveEntityTree(entity, source, target, resolve));
				}
				yield copy;
			}
			default -> original;
		};
	}

	static void moveEntityTree(CompoundTag data, ResourceKey<Level> source, ResourceKey<Level> target,
			UnaryOperator<GlobalPos> resolve) {
		if (data.getStringOr("id", "").equals("minecraft:bee")) {
			move(data, "flower_pos", REMOTE_FLOWER, source, target, resolve);
			move(data, "hive_pos", REMOTE_HIVE, source, target, resolve);
		}
		for (var tag : data.getListOrEmpty("Passengers"))
			if (tag instanceof CompoundTag passenger) moveEntityTree(passenger, source, target, resolve);
	}

	private static void move(CompoundTag data, String field, String remote, ResourceKey<Level> source,
			ResourceKey<Level> target, UnaryOperator<GlobalPos> resolve) {
		// A flower learned in play or a replacement gateway exit takes precedence over an old remote link.
		var link = data.contains(field) ? data.read(field, BlockPos.CODEC).map(pos -> GlobalPos.of(source, pos))
			: data.read(remote, GlobalPos.CODEC);
		link.map(resolve).ifPresent(next -> {
			if (next.dimension().equals(target)) {
				data.store(field, BlockPos.CODEC, next.pos());
				data.remove(remote);
			} else {
				data.store(remote, GlobalPos.CODEC, next);
				data.remove(field);
			}
		});
	}
}
