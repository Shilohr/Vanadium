package dev.vanadium.space;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import dev.vanadium.cube.SeamLayout;
import dev.vanadium.gravity.GravityEntityAccess;
import dev.vanadium.space.simulation.CollisionModel;
import dev.vanadium.terrain.TerrainFace;
import dev.vanadium.terrain.TerrainPoint;
import dev.vanadium.time.CubeTime;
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
		ServerPlayer player = source.getPlayerOrException();
		var solar = SolarWorld.of(source.getServer());
		if (solar != null) {
			String id = solar.simulation().body("moon") != null ? "moon" : solar.simulation().bodies().stream()
				.filter(b -> b.definition.landable() && !b.id().equals("home")).map(b -> b.id()).findFirst().orElse("");
			if (solar.repairMoonOrbit()) {
				var moon = solar.simulation().body("moon");
				long distance = Math.round(moon.position.distanceTo(solar.simulation().body("home").position));
				source.sendSuccess(() -> Component.literal("Repaired " + moon.definition.name()
					+ "'s orbit: " + distance + " blocks from the parent center."), true);
			}
			return teleport(source, id);
		}
		ServerLevel moon = source.getServer().getLevel(CelestialWorld.MOON);
		CelestialSystem system = CelestialWorld.of(source.getServer().overworld());
		SeamLayout layout = moon == null ? null : SeamLayout.of(moon);
		if (system == null || layout == null || !layout.moon) {
			source.sendFailure(Component.literal("This world has no Vanadium moon."));
			return 0;
		}
		return land(source, player, moon, system, layout, CelestialWorld.ticks(moon), null, "Moon");
	}

	static int teleport(CommandSourceStack source, String id) throws CommandSyntaxException {
		var world = SolarWorld.of(source.getServer());
		var body = world == null ? null : world.simulation().body(id);
		if (body == null || !body.definition.landable()) {
			source.sendFailure(Component.literal("No landable body with ID " + id));
			return 0;
		}
		ServerPlayer player = source.getPlayerOrException();
		var parent = world.simulation().body(body.definition.parent());
		if (parent != null && CollisionModel.touching(parent, body)) {
			source.sendFailure(Component.literal(body.definition.name() + " overlaps " + parent.definition.name() + "."));
			return 0;
		}
		ServerLevel destination = world.ensureLevel(id);
		return land(source, player, destination, world.system(), SeamLayout.of(destination),
			world.simulation().ticks(), world, body.definition.name());
	}

	private static int land(CommandSourceStack source, ServerPlayer player, ServerLevel destination,
			CelestialSystem system, SeamLayout layout, double ticks, @Nullable SolarWorld world, String name) {
		var columns = candidates(system, layout, ticks);
		boolean daylight = false;
		for (var column : columns) {
			ServerLevel level = destination;
			BlockPos floor;
			if (world != null && destination.getChunkSource().getGenerator() instanceof BodyChunkGenerator) {
				int face = layout.faceIndexAt(column.getX());
				var surface = world.surfaceAt(layout.body.id(), TerrainFace.values()[face], column.getX() - layout.offsetX(face), column.getZ());
				if (surface == null) continue;
				level = source.getServer().getLevel(surface.dimension());
				floor = surface.pos();
			} else {
				if (!level.getWorldBorder().isWithinBounds(column)) continue;
				// Level#getHeight returns minimum Y for an unloaded chunk. Read actual terrain, including builds.
				var chunk = level.getChunk(column);
				int y = chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, column.getX() & 15, column.getZ() & 15);
				floor = new BlockPos(column.getX(), y, column.getZ());
			}
			if (floor.getY() < level.getMinY() || floor.getY() + 3 > level.getMaxY()) continue;
			Vec3 feet = Vec3.atBottomCenterOf(floor.above()).add(0, 0.05, 0);
			var point = TerrainPoint.at(level, feet);
			if (point == null || brightness(system, point, ticks) <= 0) continue;
			daylight = true;
			if (!clearLanding(level, player, floor, feet)) continue;
			if (world != null) world.send(player);
			player.stopFallFlying();
			var arrived = player.teleport(new TeleportTransition(level, feet, Vec3.ZERO, player.getYRot(), 0, entity -> {
				entity.resetFallDistance();
				((GravityEntityAccess) entity).vanadium$setSpaceFace(-1);
			}));
			if (arrived == null) return 0;
			source.sendSuccess(() -> Component.literal(world == null ? "Teleported to the moon's sunlit surface."
				: "Landed on " + name + " [" + layout.body.id() + "]"), true);
			return 1;
		}
		String message = daylight ? "No clear, dry ground at the sunlit landing sites on " + name + "."
			: system.sunlight(layout.body, Vec3.ZERO, ticks) < 0.05 ? name + " is eclipsed. Try again later."
			: "No landing site on " + name + " has enough daylight right now.";
		source.sendFailure(Component.literal(message));
		return 0;
	}

	private static boolean clearLanding(ServerLevel level, ServerPlayer player, BlockPos floor, Vec3 feet) {
		var state = level.getBlockState(floor);
		if (!state.getFluidState().isEmpty() || !state.isFaceSturdy(level, floor, Direction.UP)) return false;
		var box = player.getDimensions(Pose.STANDING).makeBoundingBox(feet);
		return level.getWorldBorder().isWithinBounds(box) && level.noCollision(player, box) && !level.containsAnyLiquid(box)
			&& level.canSeeSky(floor.above());
	}

	/** Rank inset face patches by real solar elevation and eclipse visibility before loading any chunks. */
	static List<BlockPos> candidates(CelestialSystem system, double ticks) {
		SeamLayout layout = SeamLayout.moon(system.moonRadius, system.moonRounding);
		return candidates(system, layout, ticks);
	}

	static List<BlockPos> candidates(CelestialSystem system, SeamLayout layout, double ticks) {
		int inset = Math.min(layout.radius / 2, Math.max(1, layout.radius - layout.edgeRounding() - 4));
		int[] offsets = {0, -inset, inset, -inset / 2, inset / 2};
		var columns = new LinkedHashSet<BlockPos>();
		for (int face = 0; face < SeamLayout.FACES.length; face++) {
			for (int x : offsets) {
				for (int z : offsets) {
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
		return brightness(system, new TerrainPoint(layout, face, layout.cubeOffset(face, storage.x, storage.y, storage.z)), ticks);
	}

	private static double brightness(CelestialSystem system, TerrainPoint point, double ticks) {
		var layout = point.layout();
		Vec3 sun = system.sunDirection(layout.body, point.local(), ticks);
		// On tiny moons the regional lighting normal can blend well into a flat face. Require daylight above
		// both that normal and the actual landing face, rather than accepting sunlight from behind its blocks.
		double elevation = Math.min(CubeTime.surfaceNormal(point).dot(sun), layout.faceDown(point.region()).reverse().dot(sun));
		if (elevation < 0.25) return 0;
		double visible = system.sunlight(layout.body, point.local(), ticks);
		return visible < 0.05 ? 0 : elevation * visible;
	}
}
