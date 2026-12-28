package dev.vanadium.client.mixin.world;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import dev.vanadium.client.CrossingCarts;
import dev.vanadium.client.CubeFlight;
import dev.vanadium.seam.SeamCrossing;
import dev.vanadium.seam.SeamInteraction;
import dev.vanadium.cube.SeamLayout;
import dev.vanadium.gravity.FireworkAttachmentAccess;
import dev.vanadium.terrain.TerrainView;
import dev.vanadium.terrain.TerrainMovement;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.network.protocol.game.ClientboundMoveMinecartPacket;
import net.minecraft.network.protocol.game.ClientboundEntityPositionSyncPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.BaseRailBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.vehicle.minecart.AbstractMinecart;
import net.minecraft.world.entity.vehicle.minecart.NewMinecartBehavior;
import net.minecraft.world.entity.vehicle.minecart.OldMinecartBehavior;
import net.minecraft.world.phys.Vec3;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * A move across a seam is too far to interpolate, so vanilla puts the old position on the new one. The entity then
 * stands still until the next tick, a skip of a frame or two. Here the old position goes through the same face
 * motion, and the entity moves on smoothly in the new region.
 */
@Mixin(ClientPacketListener.class)
public abstract class ClientPacketListenerMixin implements TerrainView.Connection {
	@Unique private final TerrainView vanadium$pageView = new TerrainView();
	@Override public TerrainView vanadium$terrainView() { return vanadium$pageView; }

	@org.spongepowered.asm.mixin.Shadow private void notifyPlayerLoaded() { throw new AssertionError(); }

	/** Spawn precedes attachment metadata: a boost initially added in an unloaded chunk is not yet ticking. */
	@Inject(method = "handleSetEntityData", at = @At("TAIL"))
	private void vanadium$startAttachedBoost(ClientboundSetEntityDataPacket packet, CallbackInfo ci) {
		var level = Minecraft.getInstance().level;
		if (level == null) return;
		Entity entity = level.getEntity(packet.id());
		if (entity instanceof FireworkAttachmentAccess && entity.isAlwaysTicking()) {
			((ClientLevelAccessor) level).vanadium$tickingEntities().add(entity);
		}
	}

	@WrapOperation(method = "handleSoundEntityEvent", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/multiplayer/ClientLevel;playSeededSound(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/core/Holder;Lnet/minecraft/sounds/SoundSource;FFJ)V"))
	private void vanadium$hearCarriedLaunch(ClientLevel level, Entity except, Entity sourceEntity,
			Holder<SoundEvent> sound, SoundSource source,
			float volume, float pitch, long seed, Operation<Void> original) {
		Minecraft client = Minecraft.getInstance();
		if (sourceEntity == client.player && sound.value() == SoundEvents.FIREWORK_ROCKET_LAUNCH
			&& SeamLayout.of(level) != null) {
			// Even an entity's current tick position can be outside the interpolated camera's hearing range.
			// The rider hears its own attached launch locally; observers keep the moving positional sound.
			client.getSoundManager().play(new SimpleSoundInstance(
				sound.value().location(), source, volume, pitch, RandomSource.create(seed),
				false, 0, SoundInstance.Attenuation.NONE, 0, 0, 0, true));
		} else {
			original.call(level, except, sourceEntity, sound, source, volume, pitch, seed);
		}
	}

	@Inject(method = "handleRespawn", at = @At("TAIL"))
	private void vanadium$carryBodyFrame(CallbackInfo ci) {
		Minecraft client = Minecraft.getInstance();
		if (client.player != null && CubeFlight.finishBodyTransfer(client.player)) {
			client.gui.setScreen(null);
			this.notifyPlayerLoaded();
		}
	}

	/** A seam crossing moves the entity less than this far from where the face motion puts it, in blocks. */
	@Unique private static final double MAX_CROSSING_JUMP = 8.0;
	/** The carried positions, from the {@code setPos} call to the {@code setOldPosAndRot} call that follows it. */
	@Unique private static CrossingCarts.@Nullable Carried vanadium$crossed;
	/** Whether the vehicle of the player just crossed and turned the player with it, until vanilla places the rider. */
	@Unique private static boolean vanadium$riderCarried;

	@Inject(method = "handleEntityPositionSync", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/network/protocol/PacketUtils;ensureRunningOnSameThread(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketListener;Lnet/minecraft/network/PacketProcessor;)V",
		shift = At.Shift.AFTER))
	private void vanadium$carryPageVehicle(ClientboundEntityPositionSyncPacket packet, CallbackInfo ci) {
		var client = Minecraft.getInstance();
		var entity = client.level.getEntity(packet.id());
		if (entity == null || entity.isPassenger() || entity.isLocalInstanceAuthoritative()) return;
		var motion = TerrainMovement.packet(entity, packet.position().endPosition(), 32, false);
		if (motion != null) {
			motion.carry(entity);
			vanadium$riderCarried = entity.hasIndirectPassenger(client.player);
		}
	}

	@WrapOperation(method = "setValuesFromPositionPacket", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;setPos(Lnet/minecraft/world/phys/Vec3;)V"))
	private static void vanadium$carryOldPosition(Entity entity, Vec3 pos, Operation<Void> original) {
		Vec3 before = entity.position();
		Vec3 oldBefore = entity.oldPosition();
		original.call(entity, pos);
		vanadium$crossed = vanadium$carried(entity, before, oldBefore);
	}

	@WrapOperation(method = "setValuesFromPositionPacket", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;setOldPosAndRot(Lnet/minecraft/world/phys/Vec3;FF)V"))
	private static void vanadium$setCarriedOldPosition(Entity entity, Vec3 oldPos, float yRot, float xRot, Operation<Void> original) {
		if (vanadium$crossed == null) {
			original.call(entity, oldPos, yRot, xRot);
		} else {
			vanadium$easeFrom(entity, vanadium$crossed, yRot, xRot);
		}
		vanadium$crossed = null;
	}

	@WrapOperation(method = "handleEntityPositionSync", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;snapTo(Lnet/minecraft/world/phys/Vec3;FF)V"))
	private void vanadium$carryOldPositionOnSync(Entity entity, Vec3 pos, float yRot, float xRot, Operation<Void> original) {
		Vec3 before = entity.position();
		Vec3 oldBefore = entity.oldPosition();
		original.call(entity, pos, yRot, xRot);
		CrossingCarts.Carried carried = vanadium$carried(entity, before, oldBefore);
		if (carried != null) {
			vanadium$easeFrom(entity, carried, yRot, xRot);
		}
	}

	/**
	 * Puts an entity back where it was, carried into the new region, and eases it to where the server put it, as vanilla
	 * eases an ordinary move. A minecart goes from the rail before an edge to the rail across it, a block or two along
	 * the curve, and its client lags behind the server: the snap moved the rider and turned the edge camera at once.
	 */
	@Unique
	private static void vanadium$easeFrom(Entity entity, CrossingCarts.Carried carried, float yRot, float xRot) {
		if (entity == Minecraft.getInstance().player || entity.isLocalInstanceAuthoritative()) {
			entity.setOldPosAndRot(carried.old(), yRot, xRot);
			return;
		}
		Vec3 target = entity.position();
		entity.setPos(carried.position());
		entity.setOldPosAndRot(carried.old(), yRot, xRot);
		// The experimental minecart physics eases on through its steps, and the steps the server sends next end where
		// it put the cart. Eased to that place, the cart went back a block on the steps that were left, and the rider bobbed.
		if (entity instanceof AbstractMinecart cart) {
			if (cart.getBehavior() instanceof NewMinecartBehavior) {
				return;
			}
			CrossingCarts.easing(cart, carried.railWay());
		}
		entity.moveOrInterpolateTo(target, entity.getYRot(), entity.getXRot());
	}

	@Inject(method = {"handleTeleportEntity", "handleEntityPositionSync"}, at = @At("RETURN"))
	private void vanadium$endRiderCarry(CallbackInfo ci) {
		vanadium$riderCarried = false;
	}

	/**
	 * The server turns the look of a rider, but the client ignores the position and look the server sends a player who
	 * rides. The rider then kept the look and the last positions of the old region: the view turned 90 degrees at once
	 * and the camera went through the void between the regions for a tick.
	 */
	@Unique
	private static void vanadium$carryRider(Entity vehicle, int from, int to, double pivotY) {
		LocalPlayer player = Minecraft.getInstance().player;
		if (player != null && vehicle.hasIndirectPassenger(player)) {
			CubeFlight.carriedAcross(player, from, to, pivotY);
			vanadium$riderCarried = true;
		}
	}

	/** Vanilla puts the last position of the rider on the new one, and the camera stood still for a tick. */
	@WrapOperation(method = {"handleTeleportEntity", "handleEntityPositionSync"}, at = @At(value = "INVOKE", target = "Lnet/minecraft/client/player/LocalPlayer;setOldPosAndRot()V"))
	private void vanadium$keepCarriedRider(LocalPlayer player, Operation<Void> original) {
		if (!vanadium$riderCarried) {
			original.call(player);
		}
		vanadium$riderCarried = false;
	}

	/**
	 * Steps of the experimental minecart physics in another region than the steps before them are of a crossing that
	 * the cart drawn here has not reached yet, see {@link CrossingCarts#crossWhenThere}. They go back into the region
	 * of the cart until it gets there.
	 */
	@Inject(method = "handleMinecartAlongTrack", at = @At(value = "INVOKE", target = "Ljava/util/List;addAll(Ljava/util/Collection;)Z", shift = At.Shift.AFTER))
	private void vanadium$holdMinecartSteps(ClientboundMoveMinecartPacket packet, CallbackInfo ci, @Local AbstractMinecart cart, @Local NewMinecartBehavior behavior) {
		SeamLayout layout = SeamLayout.of(cart.level());
		int count = packet.lerpSteps().size();
		if (layout == null || count == 0) {
			return;
		}
		List<NewMinecartBehavior.MinecartStep> steps = behavior.lerpSteps;
		int first = steps.size() - count;
		Vec3 last = first > 0 ? steps.get(first - 1).position()
			: !behavior.currentLerpSteps.isEmpty() ? behavior.currentLerpSteps.getLast().position() : cart.position();
		Vec3 next = steps.get(first).position();
		int from = SeamInteraction.regionFace(layout, last.x, last.z);
		int to = SeamInteraction.regionFace(layout, next.x, next.z);
		if (from >= 0 && to >= 0 && from != to) {
			CrossingCarts.holdCrossing(cart, from, to);
		}
		int[] back = CrossingCarts.heldMotionBack(cart, layout);
		if (back != null) {
			for (int i = first; i < steps.size(); i++) {
				steps.set(i, SeamCrossing.turnedStep(back, steps.get(i), cart));
			}
		}
	}

	/**
	 * Where the entity was and its old position, carried into the new region, or null when the move from
	 * {@code before} is no seam crossing.
	 */
	@Unique
	private static CrossingCarts.@Nullable Carried vanadium$carried(Entity entity, Vec3 before, Vec3 oldBefore) {
		SeamLayout layout = SeamLayout.of(entity.level());
		int[] m = layout == null ? null : SeamInteraction.regionMotion(layout, before.x, before.z, entity.getX(), entity.getZ());
		// A minecart eases to the positions the server sent over the next ticks, and the teleport does not stop that.
		// The cart then went on to a target in the old region: back to it, or on a line through the void between them.
		if (m != null) {
			entity.getInterpolation().cancel();
			// The client draws a cart of the experimental physics up to three ticks behind the server, before the edge.
			// Moved to the new region at once, it went on along its steps past the diagonal there: it lay flat on the
			// wall of the edge, and the rider sat out of it. It stays and crosses when it gets there.
			if (entity instanceof AbstractMinecart cart && cart.getBehavior() instanceof NewMinecartBehavior && !cart.isLocalInstanceAuthoritative()) {
				CrossingCarts.holdCrossing(cart, SeamInteraction.regionFace(layout, before.x, before.z), SeamInteraction.regionFace(layout, entity.getX(), entity.getZ()));
				// Vanilla puts the last position of the rider on its place now, and the camera stood still for a tick.
				vanadium$riderCarried = entity.hasIndirectPassenger(Minecraft.getInstance().player);
				return new CrossingCarts.Carried(before, oldBefore, null);
			}
			vanadium$carryRider(entity, SeamInteraction.regionFace(layout, before.x, before.z), SeamInteraction.regionFace(layout, entity.getX(), entity.getZ()), before.y + entity.getBbHeight() / 2.0);
		}
		double maxSqr = MAX_CROSSING_JUMP * MAX_CROSSING_JUMP;
		// A new entity has no old position yet: it is at the origin.
		Vec3 turned = m == null ? null : SeamCrossing.turnedFeet(m, entity, before);
		if (turned == null || turned.distanceToSqr(entity.position()) > maxSqr || oldBefore.distanceToSqr(before) > maxSqr) {
			return null;
		}
		return new CrossingCarts.Carried(turned, SeamCrossing.turnedFeet(m, entity, oldBefore), vanadium$turnedRail(m, entity, before));
	}

	/**
	 * The way along the rail that a cart of the old physics left, turned into the new region, or null. The cart stands
	 * still for a few ticks after a crossing while the client waits for the server, and without a way it drew flat.
	 */
	@Unique
	private static @Nullable Vec3 vanadium$turnedRail(int[] m, Entity entity, Vec3 before) {
		if (!(entity instanceof AbstractMinecart cart) || !(cart.getBehavior() instanceof OldMinecartBehavior)) {
			return null;
		}
		// The way of vanilla, from the front to the back, but by the shape: a point 0.3 blocks along can be past the rail.
		BlockPos pos = BlockPos.containing(before);
		BlockState state = cart.level().getBlockState(pos.below()).is(BlockTags.RAILS) ? cart.level().getBlockState(pos.below()) : cart.level().getBlockState(pos);
		if (!BaseRailBlock.isRail(state)) {
			return null;
		}
		return SeamInteraction.rotate(m, SeamCrossing.railWay(SeamCrossing.railShape(state)));
	}
}
