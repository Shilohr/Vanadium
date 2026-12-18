package dev.vanadium.mixin.worldgen;

import dev.vanadium.VanadiumMod;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.WorldDimensions;
import net.minecraft.world.level.levelgen.presets.WorldPreset;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Optional;

@Mixin(WorldPresets.class)
public class WorldPresetsMixin {
	@Inject(method = "fromSettings", at = @At("HEAD"), cancellable = true)
	private static void vanadium$fromSettings(
		WorldDimensions dimensions,
		CallbackInfoReturnable<Optional<ResourceKey<WorldPreset>>> cir
	) {
		Optional<LevelStem> overworld = dimensions.get(LevelStem.OVERWORLD);
		if (overworld.isPresent() && overworld.get().generator() instanceof NoiseBasedChunkGenerator generator
			&& generator.generatorSettings().is(VanadiumMod.SEAM_SETTINGS)) {
			cir.setReturnValue(Optional.of(VanadiumMod.CUBE_PRESET));
		}
	}
}
