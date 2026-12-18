package dev.vanadium.worldgen;

import java.util.concurrent.CompletableFuture;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.Biome;

/** The initial six surface tiles. Further detail is requested incrementally from {@link PlanetSurfaceStore}. */
public final class PlanetMap {
	private PlanetMap() {}

	public static CompletableFuture<byte[]> of(ServerLevel level) {
		return PlanetSurfaceStore.of(level).base();
	}

	public static void clear() { PlanetSurfaceStore.clear(); }

	/** Generator estimates for unexplored columns; generated columns use the actual top block's map color. */
	static int color(Biome biome, int x, int z, int aboveSea, boolean water, int depth) {
		if (water) return scale(biome.getWaterColor(), Math.clamp(1 - depth / 60.0F, 0.35F, 1));
		if (aboveSea > 110 || biome.getBaseTemperature() <= 0.15F) return 0xF2F6F8;
		if (aboveSea > 80) return 0x8A8A8A;
		if (!biome.hasPrecipitation() && biome.getBaseTemperature() >= 1) return 0xD8C690;
		return biome.getGrassColor(x, z) & 0xffffff;
	}

	static int scale(int rgb, float factor) {
		return (int) ((rgb >> 16 & 255) * factor) << 16 | (int) ((rgb >> 8 & 255) * factor) << 8
			| (int) ((rgb & 255) * factor);
	}
}
