package dev.vanadium.mixin.space;

import dev.vanadium.space.SolarWorld;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.clock.ServerClockManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Forward jumps finish their intervening physical events before the shared clock advances again. */
@Mixin(ServerClockManager.class)
public abstract class ServerClockManagerMixin {
	@Shadow private MinecraftServer server;

	@Inject(method = "tick", at = @At("HEAD"), cancellable = true)
	private void vanadium$completeForwardJump(CallbackInfo ci) {
		var world = server == null ? null : SolarWorld.of(server);
		if (world != null && world.catchingUp()) ci.cancel();
	}
}
