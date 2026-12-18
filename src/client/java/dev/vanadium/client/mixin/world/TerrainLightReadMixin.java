package dev.vanadium.client.mixin.world;

import dev.vanadium.client.TerrainColumns;
import dev.vanadium.terrain.TerrainView;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LightChunkGetter;
import net.minecraft.world.level.lighting.LightEngine;
import net.minecraft.world.level.lighting.SkyLightEngine;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Renderer section copies and individual gameplay reads use the same revisioned data. Vanilla still owns its light. */
@Mixin(LightEngine.class)
public abstract class TerrainLightReadMixin {
	@Shadow @Final protected LightChunkGetter chunkSource;

	@Unique private @Nullable DataLayer vanadium$layer(int x, int y, int z) {
		if (!(chunkSource.getLevel() instanceof TerrainView.ClientLevelView level) || level.vanadium$bindings() == null) return null;
		return ((TerrainColumns.Holder) level).vanadium$columns().light(x, y, z,
			(Object) this instanceof SkyLightEngine ? LightLayer.SKY : LightLayer.BLOCK);
	}

	@Inject(method = "getDataLayerData", at = @At("HEAD"), cancellable = true)
	private void vanadium$viewSection(SectionPos pos, CallbackInfoReturnable<DataLayer> ci) {
		var data = vanadium$layer(pos.x(), pos.y(), pos.z());
		if (data != null) ci.setReturnValue(data);
	}

	@Inject(method = "getLightValue", at = @At("HEAD"), cancellable = true)
	private void vanadium$viewLight(BlockPos pos, CallbackInfoReturnable<Integer> ci) {
		var data = vanadium$layer(pos.getX() >> 4, pos.getY() >> 4, pos.getZ() >> 4);
		if (data != null) ci.setReturnValue(data.get(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15));
	}
}
