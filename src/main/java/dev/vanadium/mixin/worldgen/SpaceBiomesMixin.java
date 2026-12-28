package dev.vanadium.mixin.worldgen;

import dev.vanadium.cube.SeamLayout;
import java.util.concurrent.CompletableFuture;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.GenerationChunkHolder;
import net.minecraft.util.StaticCache2D;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.status.ChunkStatusTasks;
import net.minecraft.world.level.chunk.status.ChunkStep;
import net.minecraft.world.level.chunk.status.WorldGenContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Neighbors need the quart samples before the final block biomes are available. Keep both stages empty in space. */
@Mixin(ChunkStatusTasks.class)
abstract class SpaceBiomesMixin {
	@Inject(method = "generateNoiseBiomes", at = @At("HEAD"), cancellable = true)
	private static void vanadium$voidSamples(WorldGenContext context, ChunkStep step, StaticCache2D<GenerationChunkHolder> chunks,
			ChunkAccess chunk, CallbackInfoReturnable<CompletableFuture<ChunkAccess>> cir) {
		SeamLayout layout = SeamLayout.of(context.generator());
		if (layout == null || !layout.emptyChunk(chunk.getPos())) return;
		Holder<Biome> nothing = context.level().registryAccess().lookupOrThrow(Registries.BIOME).getOrThrow(Biomes.THE_VOID);
		((ProtoChunk) chunk).fillNoiseBiomesFromNoise(context.level().palettedContainerFactory(), (x, y, z) -> nothing);
		cir.setReturnValue(CompletableFuture.completedFuture(chunk));
	}

	@Inject(method = "upscaleBiomes", at = @At("HEAD"), cancellable = true)
	private static void vanadium$voidBiomes(WorldGenContext context, ChunkStep step, StaticCache2D<GenerationChunkHolder> chunks,
			ChunkAccess chunk, CallbackInfoReturnable<CompletableFuture<ChunkAccess>> cir) {
		SeamLayout layout = SeamLayout.of(context.generator());
		if (layout == null || !layout.emptyChunk(chunk.getPos())) return;
		Holder<Biome> nothing = context.level().registryAccess().lookupOrThrow(Registries.BIOME).getOrThrow(Biomes.THE_VOID);
		chunk.fillBiomes((x, y, z) -> nothing);
		cir.setReturnValue(CompletableFuture.completedFuture(chunk));
	}
}
