package dev.vanadium.mixin.weather;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import dev.vanadium.weather.WeatherWorld;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.commands.WeatherCommand;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(WeatherCommand.class)
public abstract class WeatherCommandSourceMixin {
	@WrapOperation(method = {"setClear", "setRain", "setThunder"}, at = @At(value = "INVOKE",
		target = "Lnet/minecraft/server/MinecraftServer;setWeatherParameters(IIZZ)V"))
	private static void vanadium$localWeather(MinecraftServer server, int clear, int rain, boolean raining, boolean thunder,
			Operation<Void> original, @Local(argsOnly = true) CommandSourceStack source) {
		WeatherWorld.withCommandTarget(source.getLevel(), () -> original.call(server, clear, rain, raining, thunder));
	}
}
