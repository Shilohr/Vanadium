package dev.vanadium.mixin.tracking;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import dev.vanadium.gravity.FireworkAttachmentAccess;
import dev.vanadium.seam.SeamInteraction;
import dev.vanadium.cube.SeamLayout;
import dev.vanadium.terrain.TerrainMovement;
import dev.vanadium.terrain.TerrainStorage;
import dev.vanadium.terrain.TerrainView;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.network.ServerPlayerConnection;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.world.entity.Entity;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Set;

/**
 * An entity on another face is stored hundreds of blocks from the player, but it shows across the seam next to the
 * player. Its tracking distance is measured to the player position moved into the region of the entity. Vanilla
 * still requires that the player tracks the chunk of the entity, which holds only for chunks seen across seams.
 */
@Mixin(targets = "net.minecraft.server.level.ChunkMap$TrackedEntity")
public abstract class ChunkMapTrackedEntityMixin implements TerrainView.Tracker {
	@Shadow @Final private Entity entity;
	@Shadow @Final private Set<ServerPlayerConnection> seenBy;
	@Shadow public abstract void removePlayer(ServerPlayer player);

	@Override public void vanadium$updateRemoteObservers() {
		// The source can leave a subscribed column without either observer moving a section.
		java.util.List<ServerPlayer> lost = null;
		for (var connection : seenBy) {
			var player = connection.getPlayer();
			if (player.level() != entity.level() && ((TerrainView.Connection) player.connection).vanadium$terrainView()
				.observed(entity, player, false) == null) {
				if (lost == null) lost = new java.util.ArrayList<>();
				lost.add(player);
			}
		}
		if (lost != null) lost.forEach(this::removePlayer);
		TerrainStorage.updateRemoteObservers(entity.getRootVehicle(), (ChunkMap.TrackedEntity) (Object) this);
	}

	@Inject(method = "updatePlayer", at = @At("HEAD"))
	private void vanadium$refreshObserver(ServerPlayer player, CallbackInfo ci) {
		((TerrainView.Connection) player.connection).vanadium$terrainView().beforeTrackingMove(player);
	}

	@Inject(method = "updatePlayer", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerEntity;addPairing(Lnet/minecraft/server/level/ServerPlayer;)V"))
	private void vanadium$beforePairing(ServerPlayer player, CallbackInfo ci) {
		var view = ((TerrainView.Connection) player.connection).vanadium$terrainView();
		if (entity.level() != player.level()) view.pairedAcrossLevels((ChunkMap.TrackedEntity) (Object) this);
		view.syncEntity(entity, player);
	}

	@Inject(method = "updatePlayer", at = @At("RETURN"))
	private void vanadium$stationaryObserver(ServerPlayer player, CallbackInfo ci) {
		if (seenBy.contains(player.connection)) ((TerrainView.Connection) player.connection).vanadium$terrainView().syncEntity(entity, player);
	}

	@WrapOperation(method = {"sendToTrackingPlayers", "sendToTrackingPlayersFiltered"}, at = @At(value = "INVOKE",
		target = "Lnet/minecraft/server/network/ServerPlayerConnection;send(Lnet/minecraft/network/protocol/Packet;)V"))
	private void vanadium$beforeTrackedPacket(ServerPlayerConnection connection, Packet<?> packet, Operation<Void> send) {
		var player = connection.getPlayer();
		var view = ((TerrainView.Connection) player.connection).vanadium$terrainView();
		if (player.level() != entity.level() && view.observed(entity, player, false) == null) return;
		view.syncEntity(entity, player);
		send.call(connection, packet);
	}

	@WrapOperation(method = {"removePlayer", "broadcastRemoved"}, at = @At(value = "INVOKE",
		target = "Lnet/minecraft/server/level/ServerEntity;removePairing(Lnet/minecraft/server/level/ServerPlayer;)V"))
	private void vanadium$endPairing(net.minecraft.server.level.ServerEntity tracker, ServerPlayer player, Operation<Void> remove) {
		((TerrainView.Connection) player.connection).vanadium$terrainView().unpaired((ChunkMap.TrackedEntity) (Object) this, entity.getId());
		remove.call(tracker, player);
	}

	@ModifyExpressionValue(method = "updatePlayer", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/phys/Vec3;subtract(Lnet/minecraft/world/phys/Vec3;)Lnet/minecraft/world/phys/Vec3;"))
	private Vec3 vanadium$viewDistance(Vec3 difference, @Local(argsOnly = true) ServerPlayer player) {
		var motion = ((TerrainView.Connection) player.connection).vanadium$terrainView().observed(entity, player, false);
		return motion == null ? difference : player.position().subtract(motion.feet(entity, entity.position()));
	}

	@ModifyExpressionValue(method = "updatePlayer", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ChunkMap;isChunkTracked(Lnet/minecraft/server/level/ServerPlayer;II)Z"))
	private boolean vanadium$tracksProjectedSource(boolean tracked, @Local(argsOnly = true) ServerPlayer player) {
		return tracked && entity.level() == player.level() || ((TerrainView.Connection) player.connection).vanadium$terrainView()
			.observed(entity, player, seenBy.contains(player.connection)) != null;
	}

	@ModifyVariable(method = "updatePlayer", at = @At("STORE"), ordinal = 0)
	private boolean vanadium$trackBoostWithRider(boolean visible, @Local(argsOnly = true) ServerPlayer player) {
		// The rider needs the entity to simulate its boost. At orbital speed the previous rocket position can
		// be outside tracking range, and its current chunk may still be pending delivery.
		return visible || entity.hasIndirectPassenger(player) && entity.level() == player.level()
			&& TerrainMovement.source(entity) != null && entity.broadcastToPlayer(player)
			|| this.entity instanceof FireworkAttachmentAccess boost
			&& player.getUUID().equals(boost.vanadium$boostedEntity()) && this.entity.level() == player.level()
			&& this.entity.isAlwaysTicking() && this.entity.broadcastToPlayer(player);
	}

	@ModifyExpressionValue(method = "updatePlayer", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerPlayer;position()Lnet/minecraft/world/phys/Vec3;"))
	private Vec3 vanadium$playerInEntityFrame(Vec3 player) {
		SeamLayout layout = SeamLayout.of(this.entity.level());
		if (layout == null) {
			return player;
		}
		int playerFace = SeamInteraction.regionFace(layout, player.x, player.z);
		int entityFace = SeamInteraction.regionFace(layout, this.entity.getX(), this.entity.getZ());
		return playerFace < 0 || entityFace < 0 || playerFace == entityFace ? player : SeamInteraction.move(layout.motion(playerFace, entityFace), player);
	}
}
