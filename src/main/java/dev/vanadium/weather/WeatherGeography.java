package dev.vanadium.weather;

import dev.vanadium.cube.SeamLayout;
import dev.vanadium.worldgen.PlanetSurface;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CancellationException;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;
import net.minecraft.world.phys.Vec3;

/** One bounded generator-only survey. Neither generated chunks nor player edits can alter the planetary climate. */
final class WeatherGeography {
	private WeatherGeography() {}

	static float[] sample(ServerLevel level) {
		SeamLayout layout = SeamLayout.of(level);
		var generator = level.getChunkSource().getGenerator();
		var random = level.getChunkSource().randomState();
		var climate = random.createClimateSampler(SamplerContext.builder().enableCaches().build());
		var biomes = generator.getBiomeSource().createResolver(climate);
		float[] map = new float[WeatherGrid.COUNT * 4];
		Map<Vec3, float[]> shared = new HashMap<>();
		for (int i = 0; i < WeatherGrid.COUNT; i++) {
			if (Thread.currentThread().isInterrupted()) throw new CancellationException("Weather survey stopped");
			Vec3 d = WeatherGrid.DIRECTIONS[i];
			float[] data = shared.get(d);
			if (data == null) {
				int face = PlanetSurface.STORAGE_FACE[PlanetSurface.face(d)];
				Vec3 local = PlanetSurface.localDirection(layout, d);
				double height = layout.radius;
				int x = 0, z = 0, floor = 0, sea = 0, top = 0;
				for (int j = 0; j < 3; j++) {
					x = layout.offsetX(face) + (int) Math.floor(local.x * height + 0.5);
					z = (int) Math.floor(local.z * height + 0.5);
					floor = generator.getFirstFreeHeight(x, z, Heightmap.Types.OCEAN_FLOOR_WG, level, random);
					sea = layout.seaLevelAt(x, z, generator.getSeaLevel());
					top = Math.max(floor, sea);
					height = Math.max(1, top - layout.centerY - 0.5);
				}
				var biome = biomes.getNoiseBiome(x >> 2, top >> 2, z >> 2).value();
				float moisture = WeatherGrid.clamp(0.5 + 0.6 * climate.humidity().sampleValue(x, top, z));
				if (!biome.hasPrecipitation()) moisture *= 0.15F;
				data = new float[] {floor < sea ? 1 : 0, moisture,
					WeatherGrid.clamp((biome.getBaseTemperature() + 0.5) / 2.0), Math.max(0, floor - sea) / 256F};
				shared.put(d, data);
			}
			System.arraycopy(data, 0, map, i * 4, 4);
		}
		return map;
	}
}
