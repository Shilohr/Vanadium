package dev.vanadium.mixin.weather;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.vanadium.time.CubeTime;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.level.ServerLevelAccessor;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(Monster.class)
public abstract class MonsterWeatherMixin {
	@WrapMethod(method = "isDarkEnoughToSpawn")
	private static boolean vanadium$spawnWeather(ServerLevelAccessor level, BlockPos pos, RandomSource random, Operation<Boolean> original) {
		return CubeTime.at(level.getLevel(), pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5, () -> original.call(level, pos, random));
	}
}
