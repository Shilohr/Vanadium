package dev.vanadium.terrain;

import dev.vanadium.gravity.FireworkAttachmentAccess;
import dev.vanadium.seam.SeamCrossing;
import dev.vanadium.space.CelestialWorld;
import dev.vanadium.space.SolarWorld;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.PositionAndRotation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.entity.PositionPath;
import net.minecraft.world.entity.PositionStep;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.vehicle.minecart.AbstractMinecart;
import net.minecraft.world.entity.vehicle.minecart.NewMinecartBehavior;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.UUID;

/** A rigid change of chart for an entity graph on one body-local lattice. */
public record TerrainMovement(TerrainFrame from, TerrainFrame to) {
	public interface History { void vanadium$turnMovement(TerrainMovement motion); }
	public interface Interpolation { void vanadium$turnInterpolation(Entity entity, TerrainMovement motion); }

	public Vec3 feet(Entity entity, Vec3 feet) {
		double half = entity.getBbHeight() * 0.5;
		return from.pointTo(to, feet.add(0, half, 0)).subtract(0, half, 0);
	}

	public PositionStep step(Entity entity, PositionStep step) {
		return new PositionStep(feet(entity, step.position()), step.tickOffset());
	}

	public PositionPath path(Entity entity, PositionPath path) {
		return path instanceof PositionPath.Stepped stepped
			? new PositionPath.Stepped(feet(entity, path.endPosition()), stepped.steps().stream().map(s -> step(entity, s)).toList(), stepped.startImmediately())
			: PositionPath.of(feet(entity, path.endPosition()));
	}

	public NewMinecartBehavior.MinecartStep cartStep(AbstractMinecart cart, NewMinecartBehavior.MinecartStep step) {
		var feet = feet(cart, step.position());
		return from.face() == to.face() ? new NewMinecartBehavior.MinecartStep(feet, step.movement(), step.yRot(), step.xRot(), step.weight())
			: SeamCrossing.turnedStep(step, cart.isFlipped(), feet, v -> from.vectorTo(to, v));
	}

	public Vec2 look(Entity entity, float yaw, float pitch) {
		if (entity instanceof AbstractMinecart cart && cart.getBehavior() instanceof NewMinecartBehavior && from.face() != to.face()) {
			var pose = cartStep(cart, new NewMinecartBehavior.MinecartStep(cart.position(), Vec3.ZERO, yaw, pitch, 0));
			return new Vec2(pose.xRot(), pose.yRot());
		}
		return from.lookTo(to, yaw, pitch);
	}

	public PositionMoveRotation pose(Entity entity, PositionMoveRotation pose) {
		var look = look(entity, pose.yRot(), pose.xRot());
		return new PositionMoveRotation(feet(entity, pose.position()), from.vectorTo(to, pose.deltaMovement()), look.y, look.x);
	}

	public void turnPose(Entity entity, PositionAndRotation.Mutable pose) {
		var look = look(entity, pose.yRot(), pose.xRot());
		pose.set(feet(entity, pose.position()), look.y, look.x);
	}

	/** Capture provenance before moving: the accepted displacement can extend beyond the source slot. */
	public static TerrainResolver.@Nullable Frame source(Entity root) {
		var resolver = TerrainView.bindings(root.level());
		if (resolver == null || !resolver.hasPages() && resolver.generation() == null) return null;
		return resolver.frameAt(GlobalPos.of(root.level().dimension(), root.blockPosition()));
	}

	public static void afterMove(Entity root, TerrainResolver.@Nullable Frame source) {
		if (source == null || root.isRemoved() || root.isPassenger()) return;
		var resolver = TerrainView.bindings(root.level());
		var cell = source.coordinates().cellAt(root.getBoundingBox().getCenter());
		var owner = resolver.owner(cell);
		boolean legacy = resolver.legacy() != null && resolver.legacy().container().equals(source.container());
		if (root.level() instanceof ServerLevel level && (owner == null && resolver.generation() != null
			|| owner != null && owner.container().dimension() != level.dimension()))
			TerrainStorage.of(level.getServer()).crossings.put(root, source);
		else if (!legacy && owner != null && !source.equals(owner) && owner.container().dimension() == root.level().dimension())
			new TerrainMovement(source.coordinates(), owner.coordinates()).carry(root);
	}

	/** The client keeps using its displayed level until the server has accepted the step and changed dimensions. */
	public static void accepted(Entity root) {
		var source = source(root);
		if (source == null) return;
		var resolver = TerrainView.bindings(root.level());
		var owner = resolver.owner(source.coordinates().cellAt(root.getBoundingBox().getCenter()));
		if (owner == null && resolver.generation() != null || owner != null && owner.container().dimension() != root.level().dimension())
			afterMove(root, source);
	}

	static void crossContainer(Entity root, TerrainResolver.Frame source) {
		if (root.isRemoved() || root.isPassenger() || !(root.level() instanceof ServerLevel level)
			|| level.dimension() != source.container().dimension() || SolarWorld.retired(level)) return;
		var resolver = TerrainBlockAccess.bindings(level);
		var here = resolver.frameAt(GlobalPos.of(level.dimension(), root.blockPosition()));
		if (here != null && !here.equals(source)) return; // Another accepted step or a teleport already changed chart.
		var cell = source.coordinates().cellAt(root.getBoundingBox().getCenter());
		var owner = resolver.owner(cell);
		var extent = resolver.generation();
		if (extent != null) {
			var legacy = resolver.legacy();
			boolean nativeLevel = level.dimension() == legacy.container().dimension();
			double altitude = extent.altitude(cell);
			// Legacy orbital flight stays in its space strip. Re-enter a bank near the actual physical surface.
			if (nativeLevel && altitude > TerrainEnvelope.CRUST_MARGIN + TerrainBank.MARGIN) return;
			if (!nativeLevel && altitude > TerrainEnvelope.CRUST_MARGIN + 2 * TerrainBank.MARGIN) owner = resolver.space();
			else if (owner == null)
				owner = SolarWorld.of(level.getServer()).terrainAt(((dev.vanadium.space.BodyChunkGenerator)
					level.getChunkSource().getGenerator()).definition.id(), cell);
		}
		if (owner == null || owner.container().dimension() == level.dimension()) return;
		var target = level.getServer().getLevel(owner.container().dimension());
		var motion = new TerrainMovement(source.coordinates(), owner.coordinates());
		target.getChunkAt(BlockPos.containing(motion.feet(root, root.position())));
		CelestialWorld.transfer(root, target, member -> {
			if (member instanceof ServerPlayer player)
				net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.send(player, new TerrainView.Handoff(target.dimension()));
			var pose = motion.pose(member, PositionMoveRotation.of(member));
			return new TeleportTransition(target, pose.position(), pose.deltaMovement(), pose.yRot(), pose.xRot(),
				TeleportTransition.DO_NOTHING);
		});
	}

	/** Only a canonical, physically nearby destination can denote the other end of an ordinary move. */
	public static @Nullable TerrainMovement packet(Entity root, Vec3 requested, double reach, boolean requireOwner) {
		var source = source(root);
		if (source == null || !Double.isFinite(requested.x) || !Double.isFinite(requested.y) || !Double.isFinite(requested.z))
			return null;
		var level = root.level();
		var center = requested.add(0, root.getBbHeight() * 0.5, 0);
		var block = BlockPos.containing(center);
		var resolver = TerrainView.bindings(level);
		if (resolver.legacy() != null && source.container().equals(resolver.legacy().container())) return null;
		var target = resolver.pageFrameAt(level.dimension(), block);
		if (target == null || target == source || block.getY() < target.container().minY() || block.getY() > target.container().maxY())
			return null;
		// Check the exact logical distance first. Opposite extremes of the signed-long domain are valid pages
		// but subtracting their anchors would overflow. Never project an untrusted packet between such frames.
		var cell = target.coordinates().cellAt(center);
		if (requireOwner && resolver.owner(cell) != target) return null;
		var here = source.coordinates().cellAt(root.getBoundingBox().getCenter());
		long limit = (long) Math.ceil(reach) + 1;
		if (!near(here.x(), cell.x(), limit) || !near(here.y(), cell.y(), limit) || !near(here.z(), cell.z(), limit))
			return null;
		var motion = new TerrainMovement(source.coordinates(), target.coordinates());
		return motion.feet(root, root.position()).distanceToSqr(requested) <= reach * reach ? motion : null;
	}

	private static boolean near(long a, long b, long limit) {
		return Math.max(a, b) <= Math.min(Math.min(a, b), Long.MAX_VALUE - limit) + limit;
	}

	public void carry(Entity root) {
		var graph = new ArrayList<Entity>();
		root.getSelfAndPassengers().forEach(graph::add);
		var riders = new HashSet<UUID>();
		for (var entity : graph) if (entity instanceof LivingEntity) riders.add(entity.getUUID());
		if (!riders.isEmpty()) {
			// A rocket can be a tick behind its rider, even outside its old section at flight speed.
			var entities = root.level() instanceof ServerLevel server ? server.getAllEntities()
				: ((TerrainView.ClientLevelView) root.level()).vanadium$loadedEntities();
			for (var entity : entities)
				if (entity instanceof FireworkAttachmentAccess boost && !entity.isRemoved() && riders.contains(boost.vanadium$boostedEntity()))
					graph.add(entity);
		}
		if (root.level() instanceof ServerLevel level) level.getChunkAt(BlockPos.containing(feet(root, root.position())));
		for (var entity : graph) {
			turnEntity(entity);
			if (entity instanceof Mob mob && entity.level() instanceof ServerLevel) mob.getNavigation().stop();
			if (!(entity instanceof Player)) entity.syncPosition = true;
		}
		if (root.level() instanceof TerrainView.ClientLevelView client) client.vanadium$recenterIfRiding(root);
	}

	/** Turn one live representation, including its interpolation, without changing the network delta base. */
	public void turnEntity(Entity entity) {
		var previous = feet(entity, new Vec3(entity.xo, entity.yo, entity.zo));
		var old = feet(entity, entity.oldPosition());
		var oldLook = look(entity, entity.yRotO, entity.xRotO);
		var look = look(entity, entity.getYRot(), entity.getXRot());
		((History) entity).vanadium$turnMovement(this);
		var interpolation = entity.getInterpolation();
		if (interpolation instanceof Interpolation history) history.vanadium$turnInterpolation(entity, this);
		else {
			interpolation.cancel();
			interpolation.interpolationTracker().clear();
		}
		if (entity instanceof AbstractMinecart cart && cart.getBehavior() instanceof NewMinecartBehavior behavior)
			((Interpolation) behavior).vanadium$turnInterpolation(cart, this);
		entity.setPos(feet(entity, entity.position()));
		entity.setDeltaMovement(from.vectorTo(to, entity.getDeltaMovement()));
		entity.setYRot(look.y);
		entity.setXRot(look.x);
		entity.setOldPosAndRot(old, oldLook.y, oldLook.x);
		entity.xo = previous.x;
		entity.yo = previous.y;
		entity.zo = previous.z;
		if (entity instanceof LivingEntity living) {
			living.yBodyRot = from.lookTo(to, living.yBodyRot, 0).y;
			living.yBodyRotO = from.lookTo(to, living.yBodyRotO, 0).y;
			living.yHeadRot = from.lookTo(to, living.yHeadRot, 0).y;
			living.yHeadRotO = from.lookTo(to, living.yHeadRotO, 0).y;
		}
	}
}
