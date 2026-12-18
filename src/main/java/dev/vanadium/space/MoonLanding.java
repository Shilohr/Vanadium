package dev.vanadium.space;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import dev.vanadium.cube.SeamLayout;
import dev.vanadium.gravity.GravityEntityAccess;
import dev.vanadium.seam.SeamInteraction;
import dev.vanadium.time.CubeTime;
import dev.vanadium.terrain.TerrainFace;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;

/** A command landing uses the current daylight and actual blocks, including edits to the lunar terrain. */
final class MoonLanding {
	private MoonLanding() {}

	static int teleport(CommandSourceStack source) throws CommandSyntaxException {
		var solar = SolarWorld.of(source.getServer());
		if (solar != null) {
			String id = solar.simulation().body("moon") != null ? "moon" : solar.simulation().bodies().stream()
				.filter(b -> b.definition.landable() && !b.id().equals("home")).map(b -> b.id()).findFirst().orElse("");
			return teleport(source, id);
		}
		ServerPlayer player = source.getPlayerOrException();
		ServerLevel moon = source.getServer().getLevel(CelestialWorld.MOON);
		CelestialSystem system = CelestialWorld.of(source.getServer().overworld());
		SeamLayout layout = moon == null ? null : SeamLayout.of(moon);
		if (system == null || layout == null || !layout.moon) {
			source.sendFailure(Component.literal("This world has no Vanadium moon."));
			return 0;
		}
		double ticks = CelestialWorld.ticks(moon);
		Vec3 landing = find(moon, player, system, layout, ticks);
		if (landing == null) {
			source.sendFailure(Component.literal("No clear sunlit landing spot is available on the moon right now."));
			return 0;
		}
		player.stopFallFlying();
		ServerPlayer arrived = player.teleport(new TeleportTransition(moon, landing, Vec3.ZERO,
			player.getYRot(), 0, entity -> {
				entity.resetFallDistance();
				((GravityEntityAccess) entity).vanadium$setSpaceFace(-1);
			}));
		if (arrived == null) return 0;
		source.sendSuccess(() -> Component.literal("Teleported to the moon's sunlit surface."), true);
		return 1;
	}

	static int teleport(CommandSourceStack source, String id) throws CommandSyntaxException {
		var world = SolarWorld.of(source.getServer());
		var body = world == null ? null : world.simulation().body(id);
		if (body == null || !body.definition.landable()) {
			source.sendFailure(Component.literal("No landable body with ID " + id));
			return 0;
		}
		ServerPlayer player = source.getPlayerOrException();
		ServerLevel destination = world.ensureLevel(id);
		Vec3 spot = null;
		var layout = SeamLayout.of(destination);
		double time = world.simulation().ticks();
		if (destination.getChunkSource().getGenerator() instanceof BodyChunkGenerator) {
			for (var column : candidates(world.system(), layout, time)) {
				int face = layout.faceIndexAt(column.getX());
				var floor = world.surfaceAt(id, TerrainFace.values()[face], column.getX() - layout.offsetX(face), column.getZ());
				if (floor == null) continue;
				var level = source.getServer().getLevel(floor.dimension());
				Vec3 feet = clearLanding(level, player, floor.pos());
				if (feet == null) continue;
				destination = level;
				spot = feet;
				break;
			}
		} else spot = find(destination, player, world.system(), layout, time);
		if (spot == null) {
			source.sendFailure(Component.literal("No clear sunlit landing spot on " + body.definition.name()));
			return 0;
		}
		world.send(player);
		player.stopFallFlying();
		player.teleport(new TeleportTransition(destination, spot, Vec3.ZERO, player.getYRot(), 0, arrived -> {
			arrived.resetFallDistance();
			((GravityEntityAccess) arrived).vanadium$setSpaceFace(-1);
		}));
		source.sendSuccess(() -> Component.literal("Landed on " + body.definition.name() + " [" + id + "]"), true);
		return 1;
	}

	private static @Nullable Vec3 find(ServerLevel moon, ServerPlayer player, CelestialSystem system,
			SeamLayout layout, double ticks) {
		for (BlockPos column : candidates(system, layout, ticks)) {
			if (!moon.getWorldBorder().isWithinBounds(column)) continue;
			// Check the saved/generated column, not just the analytic terrain: a player may have built here.
			// Level#getHeight returns the minimum Y for an unloaded chunk, so explicitly load the destination.
			var chunk = moon.getChunk(column);
			int y = chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, column.getX() & 15, column.getZ() & 15) + 1;
			if (y <= moon.getMinY() || y + 2 > moon.getMaxY()) continue;
			BlockPos floor = new BlockPos(column.getX(), y - 1, column.getZ());
			var feet = clearLanding(moon, player, floor);
			if (feet != null && brightness(system, layout, feet, ticks) > 0) return feet;
		}
		return null;
	}

	private static @Nullable Vec3 clearLanding(ServerLevel level, ServerPlayer player, BlockPos floor) {
		var state = level.getBlockState(floor);
		if (!state.getFluidState().isEmpty() || !state.isFaceSturdy(level, floor, Direction.UP)) return null;
		Vec3 feet = Vec3.atBottomCenterOf(floor.above()).add(0, 0.05, 0);
		var box = player.getDimensions(Pose.STANDING).makeBoundingBox(feet);
		return level.getWorldBorder().isWithinBounds(box) && level.noCollision(player, box) && !level.containsAnyLiquid(box)
			&& level.canSeeSky(floor.above()) ? feet : null;
	}

	/** Rank inset face patches by real solar elevation and eclipse visibility before loading any chunks. */
	static List<BlockPos> candidates(CelestialSystem system, double ticks) {
		SeamLayout layout = SeamLayout.moon(system.moonRadius, system.moonRounding);
		return candidates(system, layout, ticks);
	}

	static List<BlockPos> candidates(CelestialSystem system, SeamLayout layout, double ticks) {
		int inset = (int) Math.max(0, Math.min(layout.radius * 0.5, layout.radius - layout.edgeRounding() - 4));
		var columns = new LinkedHashSet<BlockPos>();
		for (int face = 0; face < SeamLayout.FACES.length; face++) {
			for (int x : new int[] {0, -inset, inset}) {
				for (int z : new int[] {0, -inset, inset}) {
					columns.add(new BlockPos(layout.offsetX(face) + x, layout.surfaceY, z));
				}
			}
		}
		record Site(BlockPos column, double light) {}
		var sites = new ArrayList<Site>();
		for (BlockPos column : columns) {
			double light = brightness(system, layout, Vec3.atCenterOf(column), ticks);
			if (light > 0) sites.add(new Site(column, light));
		}
		sites.sort(Comparator.comparingDouble(Site::light).reversed());
		return sites.stream().map(Site::column).toList();
	}

	static double brightness(CelestialSystem system, SeamLayout layout, Vec3 storage, double ticks) {
		int face = layout.regionOfX(net.minecraft.util.Mth.floor(storage.x));
		Vec3 local = layout.cubeOffset(face, storage.x, storage.y, storage.z);
		double[] up = CubeTime.surfaceNormal(layout, storage.x, storage.y, storage.z);
		Vec3 normal = SeamInteraction.rotate(layout.rotation(face), new Vec3(up[0], up[1], up[2]).normalize());
		Vec3 sun = system.sunDirection(layout.body, local, ticks);
		// On tiny moons the regional lighting normal can blend well into a flat face. Require daylight above
		// both that normal and the actual landing face, rather than accepting sunlight from behind its blocks.
		double elevation = Math.min(normal.dot(sun), layout.faceDown(face).reverse().dot(sun));
		if (elevation < 0.25) return 0;
		double visible = system.sunlight(layout.body, local, ticks);
		return visible < 0.05 ? 0 : elevation * visible;
	}
}
