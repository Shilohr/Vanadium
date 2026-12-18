package dev.vanadium.mixin.space;

import dev.vanadium.space.SolarWorld;
import dev.vanadium.terrain.TerrainTravel;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.level.storage.ValueInput;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** An offline player's first load updates the stored reference, including the next vanilla save or respawn copy. */
@Mixin(ServerPlayer.class)
public abstract class ServerPlayerMixin {
	@ModifyVariable(method = "setRespawnPosition", at = @At("HEAD"), argsOnly = true)
	private ServerPlayer.RespawnConfig vanadium$storePageOwner(ServerPlayer.RespawnConfig config) {
		return TerrainTravel.spawn(((ServerPlayer) (Object) this).level().getServer(), config);
	}

	@ModifyReturnValue(method = "findRespawnPositionAndUseSpawnBlock", at = @At("RETURN"))
	private TeleportTransition vanadium$standOnPage(TeleportTransition transition, boolean consume,
			TeleportTransition.PostTeleportTransition after) {
		var player = (ServerPlayer) (Object) this;
		var arrival = TerrainTravel.arrival(player, transition);
		return arrival == null ? TeleportTransition.missingRespawnBlock(player, after) : arrival;
	}

	@Inject(method = "readAdditionalSaveData", at = @At("RETURN"))
	private void vanadium$survivingSpawn(ValueInput input, CallbackInfo ci) {
		var player = (ServerPlayer) (Object) this;
		var previous = player.getRespawnConfig();
		var canonical = TerrainTravel.spawn(player.level().getServer(), previous);
		if (previous != canonical) player.setRespawnPosition(canonical, false);
		var world = SolarWorld.of(player.level().getServer());
		if (world != null) world.remapPlayerSpawn(player);
	}
}
