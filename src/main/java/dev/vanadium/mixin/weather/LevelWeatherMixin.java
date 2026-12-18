package dev.vanadium.mixin.weather;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.vanadium.weather.WeatherWorld;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Level.class)
public abstract class LevelWeatherMixin {
	@Inject(method = "getRainLevel", at = @At("HEAD"), cancellable = true)
	private void vanadium$regionalRain(float partial, CallbackInfoReturnable<Float> cir) {
		Level level = (Level) (Object) this;
		if (WeatherWorld.active(level)) cir.setReturnValue(WeatherWorld.rain(level));
	}
	@Inject(method = "getThunderLevel", at = @At("HEAD"), cancellable = true)
	private void vanadium$regionalThunder(float partial, CallbackInfoReturnable<Float> cir) {
		Level level = (Level) (Object) this;
		if (WeatherWorld.active(level)) cir.setReturnValue(WeatherWorld.thunder(level));
	}
	@WrapMethod(method = "precipitationAt")
	private Biome.Precipitation vanadium$precipitationHere(BlockPos pos, Operation<Biome.Precipitation> original) {
		Level level = (Level) (Object) this;
		if (!WeatherWorld.active(level)) return original.call(pos);
		Vec3 p = Vec3.atCenterOf(pos);
		if (WeatherWorld.rainAt(level, p) <= 0.2F) return Biome.Precipitation.NONE;
		return WeatherWorld.at(level, p, () -> original.call(pos));
	}
}
