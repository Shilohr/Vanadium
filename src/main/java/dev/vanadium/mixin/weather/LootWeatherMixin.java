package dev.vanadium.mixin.weather;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.vanadium.weather.WeatherWorld;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.level.storage.loot.predicates.WeatherCheck;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(WeatherCheck.class)
public abstract class LootWeatherMixin {
	@WrapMethod(method = "test(Lnet/minecraft/world/level/storage/loot/LootContext;)Z")
	private boolean vanadium$lootWeather(LootContext context, Operation<Boolean> original) {
		var position = context.getOptional(LootContextParams.ORIGIN);
		return position == null ? original.call(context) : WeatherWorld.at(context.getLevel(), position, () -> original.call(context));
	}
}
