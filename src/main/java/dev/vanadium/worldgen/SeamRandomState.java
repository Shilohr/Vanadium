package dev.vanadium.worldgen;

import dev.vanadium.cube.SeamLayout;
import dev.vanadium.mixin.worldgen.RandomStateAccessor;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;

/** Added to {@link net.minecraft.world.level.levelgen.RandomState} so that its samplers work in seam storage. */
public interface SeamRandomState {
	void vanadium$enableSeams(SeamLayout layout);

	/**
	 * On a flat cube, gives {@code finalDensity}, the terrain density of the generator settings, the flat ground of the
	 * cube, so that heights, spawn and structures find the ground that the flat blocks fill.
	 */
	void vanadium$enableFlat(net.minecraft.world.level.levelgen.densityfunction.DensityFunction finalDensity);

	/**
	 * Sets up a random state and an owned biome source: seams, flat ground, climate shift and climate rules. The layout supplies rounding. The world
	 * and the structure check of the Customize screen both use it, so that they place the same structures.
	 */
	static void setUp(RandomState random, CubeSettings settings, SeamLayout layout, NoiseGeneratorSettings noise, BiomeSource biomes) {
		// The carver context is constructed before createState attaches the generator's own layout.
		((VanillaHeights) (Object) random.verticalAnchors()).vanadium$setLayout(layout);
		((SeamRandomState) (Object) random).vanadium$enableSeams(layout);
		if (layout.flat() != null) {
			((SeamRandomState) (Object) random).vanadium$enableFlat(noise.noiseRouter().finalDensity());
		}
		if (settings.shiftsClimate()) {
			RandomStateAccessor router = (RandomStateAccessor) (Object) random;
			router.vanadium$setRouter(CubeDensityFunctions.withClimateShift(router.vanadium$getRouter(), settings.temperature(), settings.humidity()));
		}
		if (biomes instanceof CubeClimate.Source source) {
			source.vanadium$setClimate(CubeClimate.of(settings, source.vanadium$parameters(), layout));
		}
	}
}
