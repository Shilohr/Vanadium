package dev.vanadium.client.mixin.world;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import dev.vanadium.terrain.TerrainMovement;
import dev.vanadium.terrain.TerrainView;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundEntityPositionSyncPacket;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.entity.PositionPath;
import net.minecraft.world.entity.Relative;
import net.minecraft.world.entity.vehicle.minecart.AbstractMinecart;
import net.minecraft.world.entity.vehicle.minecart.NewMinecartBehavior;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;
import java.util.Set;

/** Present vanilla packets in the observer's frame. Relative paths are decoded against the original wire baseline. */
@Mixin(ClientPacketListener.class)
public abstract class TerrainObserverPacketsMixin implements TerrainView.Connection {
	@Shadow private ClientLevel level;

	@Unique private @Nullable TerrainMovement vanadium$frame(Entity entity) {
		return vanadium$terrainView().entityFrame(entity.getId(), entity.getUUID());
	}

	@Inject(method = {"clearLevel", "handleRespawn"}, at = @At("TAIL"))
	private void vanadium$releasePreviousLevel(CallbackInfo ci) {
		vanadium$terrainView().clientLevelChanged(level);
		vanadium$terrainView().prepare(null);
	}

	/** Keep held movement keys across a bank boundary. Vanilla still waits for chunks and acknowledges the new level. */
	@WrapOperation(method = "startWaitingForNewLevel", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/Minecraft;setScreenAndShow(Lnet/minecraft/client/gui/screens/Screen;)V"))
	private void vanadium$keepWalking(Minecraft client, net.minecraft.client.gui.screens.Screen loading, Operation<Void> show) {
		if (!vanadium$terrainView().steppingInto(level) || client.gui.screen() != null) show.call(client, loading);
	}

	@Inject(method = "handleAddEntity", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/multiplayer/ClientLevel;addEntity(Lnet/minecraft/world/entity/Entity;)V"))
	private void vanadium$pairInView(CallbackInfo ci, @Local Entity entity) {
		var motion = vanadium$frame(entity);
		if (motion != null) motion.turnEntity(entity);
	}

	@Inject(method = "handleRemoveEntities", at = @At("TAIL"))
	private void vanadium$endPairing(ClientboundRemoveEntitiesPacket packet, CallbackInfo ci) {
		for (int id : packet.entityIds()) vanadium$terrainView().forgetEntity(id);
	}

	@WrapMethod(method = "handleEntityPositionSync")
	private void vanadium$absolutePath(ClientboundEntityPositionSyncPacket packet, Operation<Void> handle) {
		// Off-thread vanilla queues the original packet for the client thread before looking up the entity.
		var entity = Minecraft.getInstance().isSameThread() && level != null ? level.getEntity(packet.id()) : null;
		var motion = entity == null ? null : vanadium$frame(entity);
		if (motion == null) {
			handle.call(packet);
			return;
		}
		var look = motion.look(entity, packet.yRot(), packet.xRot());
		handle.call(new ClientboundEntityPositionSyncPacket(packet.id(), motion.path(entity, packet.position()), look.y, look.x,
			motion.from().lookTo(motion.to(), packet.yHeadRot(), 0).y, packet.onGround()));
		entity.getPositionCodec().setBase(packet.position().endPosition());
	}

	@WrapOperation(method = "handleMoveEntity", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/entity/Entity;moveOrInterpolateTo(Lnet/minecraft/world/entity/PositionPath;FF)V"))
	private void vanadium$relativePathAndLook(Entity entity, PositionPath path, float yaw, float pitch, Operation<Void> move) {
		var motion = vanadium$frame(entity);
		if (motion == null) move.call(entity, path, yaw, pitch);
		else {
			var look = motion.look(entity, yaw, pitch);
			move.call(entity, motion.path(entity, path), look.y, look.x);
		}
	}

	@WrapOperation(method = "handleMoveEntity", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/entity/Entity;moveOrInterpolateTo(Lnet/minecraft/world/entity/PositionPath;)V"))
	private void vanadium$relativePath(Entity entity, PositionPath path, Operation<Void> move) {
		var motion = vanadium$frame(entity);
		move.call(entity, motion == null ? path : motion.path(entity, path));
	}

	@WrapOperation(method = "handleMoveEntity", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/entity/Entity;moveOrInterpolateTo(FF)V"))
	private void vanadium$look(Entity entity, float yaw, float pitch, Operation<Void> turn) {
		var motion = vanadium$frame(entity);
		if (motion == null) turn.call(entity, yaw, pitch);
		else {
			var look = motion.look(entity, yaw, pitch);
			turn.call(entity, look.y, look.x);
		}
	}

	@WrapOperation(method = "handleSetEntityMotion", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/entity/Entity;lerpMotion(Lnet/minecraft/world/phys/Vec3;)V"))
	private void vanadium$velocity(Entity entity, Vec3 velocity, Operation<Void> move) {
		var motion = vanadium$frame(entity);
		move.call(entity, motion == null ? velocity : motion.from().vectorTo(motion.to(), velocity));
	}

	@WrapOperation(method = "handleRotateMob", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;lerpHeadTo(F)V"))
	private void vanadium$head(Entity entity, float yaw, Operation<Void> turn) {
		var motion = vanadium$frame(entity);
		turn.call(entity, motion == null ? yaw : motion.from().lookTo(motion.to(), yaw, 0).y);
	}

	@ModifyExpressionValue(method = "handleMinecartAlongTrack", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/network/protocol/game/ClientboundMoveMinecartPacket;lerpSteps()Ljava/util/List;"))
	private List<NewMinecartBehavior.MinecartStep> vanadium$cartSteps(List<NewMinecartBehavior.MinecartStep> steps, @Local AbstractMinecart cart) {
		var motion = vanadium$frame(cart);
		return motion == null ? steps : steps.stream().map(step -> motion.cartStep(cart, step)).toList();
	}

	@WrapOperation(method = "setValuesFromPositionPacket", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/entity/PositionMoveRotation;calculateAbsolute(Lnet/minecraft/world/entity/PositionMoveRotation;Lnet/minecraft/world/entity/PositionMoveRotation;Ljava/util/Set;)Lnet/minecraft/world/entity/PositionMoveRotation;"))
	private static PositionMoveRotation vanadium$relativeTeleport(PositionMoveRotation base, PositionMoveRotation change, Set<Relative> relatives,
			Operation<PositionMoveRotation> calculate, @Local(argsOnly = true) Entity entity) {
		var listener = Minecraft.getInstance().getConnection();
		var motion = listener == null ? null : ((TerrainView.Connection) listener).vanadium$terrainView().entityFrame(entity.getId(), entity.getUUID());
		if (motion == null) return calculate.call(base, change, relatives);
		var nativeBase = new TerrainMovement(motion.to(), motion.from()).pose(entity, base);
		return motion.pose(entity, calculate.call(nativeBase, change, relatives));
	}
}
