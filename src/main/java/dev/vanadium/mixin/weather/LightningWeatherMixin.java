package dev.vanadium.mixin.weather;

import dev.vanadium.cube.SeamLayout;
import net.minecraft.world.entity.LightningBolt;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

@Mixin(LightningBolt.class)
public abstract class LightningWeatherMixin {
	@ModifyArg(method = "tick", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/level/Level;playLocalSound(DDDLnet/minecraft/sounds/SoundEvent;Lnet/minecraft/sounds/SoundSource;FFZ)V",
		ordinal = 0), index = 5)
	private float vanadium$localThunder(float volume) {
		SeamLayout layout = SeamLayout.of(((LightningBolt) (Object) this).level());
		return layout == null || layout.nether ? volume : Math.clamp(layout.radius / 32F, 3, 12);
	}
}
