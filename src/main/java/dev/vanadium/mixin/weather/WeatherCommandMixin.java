package dev.vanadium.mixin.weather;

import dev.vanadium.weather.WeatherWorld;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The server API covers /weather, commands issued from the moon, and callers from other mods. */
@Mixin(MinecraftServer.class)
public abstract class WeatherCommandMixin {
	@Inject(method = "setWeatherParameters", at = @At("TAIL"))
	private void vanadium$weatherOverride(int clearTicks, int rainTicks, boolean rain, boolean thunder, CallbackInfo ci) {
		WeatherWorld.override((MinecraftServer) (Object) this, clearTicks, rainTicks, rain, thunder);
	}
}
