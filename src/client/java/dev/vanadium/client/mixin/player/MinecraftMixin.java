package dev.vanadium.client.mixin.player;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import dev.vanadium.client.SeamClient;
import dev.vanadium.client.VanadiumClient;
import dev.vanadium.seam.SeamInteraction;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.phys.HitResult;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The crosshair target moves to the owner position after the pick, because the pick compares the block hit with
 * entity hits by distance in the region of the player.
 */
@Mixin(Minecraft.class)
public abstract class MinecraftMixin {
	// Disconnect events can run on Netty, and Minecraft drops queued tasks on disconnect. Release the
	// world's GPU resources on the render thread once all engines have detached from the old level.
	@Inject(method = "updateLevelInEngines(Lnet/minecraft/client/multiplayer/ClientLevel;Z)V", at = @At("RETURN"))
	private void vanadium$detachWorld(@Nullable ClientLevel level, boolean stopSound, CallbackInfo ci) {
		if (level == null) VanadiumClient.clearWorld();
	}

	@ModifyExpressionValue(method = "pick", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/player/LocalPlayer;raycastHitResult(FLnet/minecraft/world/entity/Entity;)Lnet/minecraft/world/phys/HitResult;"))
	private HitResult vanadium$targetOwnerBlock(HitResult hit) {
		return SeamClient.layout == null ? hit : SeamInteraction.toOwner(SeamClient.layout, hit);
	}
}
