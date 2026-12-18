package dev.vanadium.mixin.worldgen;

import dev.vanadium.worldgen.PlanetSurfaceStore;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Coalesce block edits, fluids and piston changes into a server-thread surface snapshot. */
@Mixin(LevelChunk.class)
abstract class PlanetSurfaceChunkMixin {
	@Inject(method = "setBlockState", at = @At("RETURN"))
	private void vanadium$surfaceChanged(BlockPos pos, BlockState state, int flags, CallbackInfoReturnable<BlockState> cir) {
		LevelChunk chunk = (LevelChunk) (Object) this;
		if (cir.getReturnValue() != null && chunk.getLevel() instanceof ServerLevel level)
			PlanetSurfaceStore.changed(level, chunk);
	}
}
