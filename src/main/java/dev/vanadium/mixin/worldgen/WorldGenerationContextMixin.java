package dev.vanadium.mixin.worldgen;

import dev.vanadium.cube.SeamLayout;
import dev.vanadium.worldgen.VanillaHeights;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.WorldGenerationContext;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(WorldGenerationContext.class)
public abstract class WorldGenerationContextMixin implements VanillaHeights {
	@Unique
	private @Nullable SeamLayout vanadium$layout;

	@Inject(method = "<init>(Lnet/minecraft/world/level/chunk/ChunkGenerator;Lnet/minecraft/world/level/LevelHeightAccessor;)V", at = @At("TAIL"))
	private void vanadium$findCube(ChunkGenerator generator, LevelHeightAccessor heights, CallbackInfo ci) {
		SeamLayout layout = SeamLayout.of(generator);
		// The Nether keeps its storage frame, which is the vanilla one.
		this.vanadium$layout = layout != null && !layout.nether ? layout : null;
	}

	@Override
	public @Nullable SeamLayout vanadium$layout() {
		return this.vanadium$layout;
	}

	@Override
	public void vanadium$setLayout(@Nullable SeamLayout layout) {
		this.vanadium$layout = layout;
	}
}
