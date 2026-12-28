package dev.vanadium.mixin.worldgen;

import dev.vanadium.cube.SeamLayout;
import dev.vanadium.worldgen.VanillaHeights;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.VerticalAnchor;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(VerticalAnchor.Context.class)
public abstract class VerticalAnchorContextMixin implements VanillaHeights {
	@Unique
	private @Nullable SeamLayout vanadium$layout;

	@Inject(method = "from(Lnet/minecraft/world/level/chunk/ChunkGenerator;Lnet/minecraft/world/level/LevelHeightAccessor;)Lnet/minecraft/world/level/levelgen/VerticalAnchor$Context;", at = @At("RETURN"))
	private static void vanadium$findCube(ChunkGenerator generator, LevelHeightAccessor heights, CallbackInfoReturnable<VerticalAnchor.Context> cir) {
		SeamLayout layout = SeamLayout.of(generator);
		// The Nether keeps its storage frame, which is the vanilla one.
		if (layout != null && !layout.nether) ((VanillaHeights) (Object) cir.getReturnValue()).vanadium$setLayout(layout);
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
