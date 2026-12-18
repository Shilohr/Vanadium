package dev.vanadium.mixin.weather;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.vanadium.weather.WeatherWorld;
import net.minecraft.world.entity.animal.panda.Panda;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(Panda.class)
public abstract class PandaWeatherMixin {
	@WrapOperation(method = {"tick", "isScared"}, at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/Level;isThundering()Z"))
	private boolean vanadium$pandaWeather(Level level, Operation<Boolean> original) {
		return WeatherWorld.at(level, ((Panda) (Object) this).position(), () -> original.call(level));
	}
}
