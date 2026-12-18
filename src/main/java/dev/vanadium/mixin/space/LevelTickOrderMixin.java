package dev.vanadium.mixin.space;

import dev.vanadium.space.TerrainTickOrder;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Level.class)
public abstract class LevelTickOrderMixin {
	@Inject(method = "nextSubTickCount", at = @At("HEAD"), cancellable = true)
	private void vanadium$nextTerrainOrder(CallbackInfoReturnable<Long> cir) {
		if (this instanceof TerrainTickOrder.LevelClock level) {
			var clock = level.vanadium$tickOrder();
			if (clock != null) cir.setReturnValue(clock.next());
		}
	}
}
