package dev.vanadium.mixin.weather;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.vanadium.weather.WeatherWorld;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerLevel.class)
public abstract class ServerWeatherMixin {
	@WrapMethod(method = "tickBlock")
	private void vanadium$scheduledWeather(BlockPos pos, net.minecraft.world.level.block.Block block, Operation<Void> original) {
		ServerLevel level = (ServerLevel) (Object) this;
		WeatherWorld.at(level, Vec3.atCenterOf(pos), () -> { original.call(pos, block); return null; });
	}

	@Inject(method = "advanceWeatherCycle", at = @At("HEAD"), cancellable = true)
	private void vanadium$regionalCycle(CallbackInfo ci) {
		ServerLevel level = (ServerLevel) (Object) this;
		if (WeatherWorld.tickRegionalCycle(level)) ci.cancel();
	}
	@WrapMethod(method = "tickThunder")
	private void vanadium$thunderHere(LevelChunk chunk, Operation<Void> original) {
		ServerLevel level = (ServerLevel) (Object) this;
		BlockPos p = chunk.getPos().getMiddleBlockPosition(level.getSeaLevel());
		WeatherWorld.at(level, Vec3.atCenterOf(p), () -> { original.call(chunk); return null; });
	}
	@WrapOperation(method = "tickThunder", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerLevel;isRainingAt(Lnet/minecraft/core/BlockPos;)Z"))
	private boolean vanadium$strikeInStorm(ServerLevel level, BlockPos pos, Operation<Boolean> original) {
		return original.call(level, pos) && (!WeatherWorld.active(level)
			|| WeatherWorld.at(level, Vec3.atCenterOf(pos), () -> WeatherWorld.thunder(level)) > 0.9F);
	}
	@WrapMethod(method = "tickPrecipitation")
	private void vanadium$precipitationHere(BlockPos pos, Operation<Void> original) {
		ServerLevel level = (ServerLevel) (Object) this;
		if (!WeatherWorld.active(level)) { original.call(pos); return; }
		Vec3 top = Vec3.atCenterOf(level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING, pos));
		WeatherWorld.at(level, top, () -> { original.call(pos); return null; });
	}
}
