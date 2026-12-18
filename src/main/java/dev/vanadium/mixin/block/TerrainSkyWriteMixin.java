package dev.vanadium.mixin.block;

import dev.vanadium.terrain.TerrainSky;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(LevelChunk.class)
public abstract class TerrainSkyWriteMixin {
	@Inject(method = "setBlockState", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/level/lighting/LevelLightEngine;checkBlock(Lnet/minecraft/core/BlockPos;)V"))
	private void vanadium$invalidateSky(BlockPos pos, BlockState state, int flags, CallbackInfoReturnable<BlockState> ci) {
		TerrainSky.changed((LevelChunk) (Object) this, pos);
	}
}
