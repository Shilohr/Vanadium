package dev.vanadium.mixin.space;

import dev.vanadium.space.SolarWorld;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Cross-dimension inheritance must progress even inside vanilla's synchronous chunk wait. */
@Mixin(targets = "net.minecraft.server.level.ServerChunkCache$MainThreadExecutor")
public abstract class ChunkDependencyMixin {
	@Shadow @Final private ServerChunkCache this$0;

	@Inject(method = "pollTask", at = @At("RETURN"), cancellable = true)
	private void vanadium$sourceTasks(CallbackInfoReturnable<Boolean> ci) {
		if (ci.getReturnValueZ()) return;
		var level = (ServerLevel) this$0.getLevel();
		var world = SolarWorld.of(level.getServer());
		if (world != null && world.terrain().pollTasks()) ci.setReturnValue(true);
	}
}
