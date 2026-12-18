package dev.vanadium.mixin.space;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import dev.vanadium.space.BodyChunkGenerator;
import net.minecraft.world.level.chunk.status.ChunkStatusTasks;
import net.minecraft.world.level.chunk.status.WorldGenContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Disabling new structures does not remove structures already placed in a retiring body. */
@Mixin(ChunkStatusTasks.class)
abstract class InheritedStartsMixin {
	@ModifyExpressionValue(method = "generateStructureStarts", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/level/levelgen/WorldOptions;generateStructures()Z"))
	private static boolean vanadium$includeSavedStarts(boolean generate, WorldGenContext context) {
		return generate || context.generator() instanceof BodyChunkGenerator body && body.inheritsTerrain();
	}
}
