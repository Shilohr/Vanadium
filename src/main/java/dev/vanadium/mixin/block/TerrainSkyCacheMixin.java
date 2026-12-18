package dev.vanadium.mixin.block;

import dev.vanadium.terrain.TerrainSkyData;
import net.minecraft.world.level.chunk.ChunkAccess;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(ChunkAccess.class)
public abstract class TerrainSkyCacheMixin implements TerrainSkyData.Cached {
	@Unique private TerrainSkyData vanadium$skySamples;
	@Override public synchronized TerrainSkyData vanadium$columnSamples() {
		if (vanadium$skySamples == null) vanadium$skySamples = new TerrainSkyData();
		return vanadium$skySamples;
	}
}
