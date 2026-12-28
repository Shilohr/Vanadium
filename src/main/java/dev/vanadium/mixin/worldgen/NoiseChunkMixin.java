package dev.vanadium.mixin.worldgen;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import dev.vanadium.worldgen.SeamAquifer;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(NoiseChunk.class)
abstract class NoiseChunkMixin {
	// NoiseChunk computes column tops in its constructor, before prepareColumn fills the same columns.
	@ModifyExpressionValue(method = "<init>", at = {
		@At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/Aquifer$Config;create"),
		@At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/Aquifer;createDisabled")
	}, require = 2)
	private Aquifer vanadium$roundShore(Aquifer aquifer, @Local(argsOnly = true) Aquifer.FluidPicker picker,
			@Local(argsOnly = true) DensityVolume volume) {
		return picker instanceof SeamAquifer.Sea sea
			? new SeamAquifer(aquifer, sea, volume.sizeX() == 1 && volume.sizeZ() == 1)
			: aquifer;
	}
}
