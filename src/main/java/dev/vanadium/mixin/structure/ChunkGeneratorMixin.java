package dev.vanadium.mixin.structure;

import dev.vanadium.VanadiumMod;
import dev.vanadium.cube.CubePlanetMath;
import dev.vanadium.cube.SeamLayout;
import dev.vanadium.worldgen.CubeSettings;
import dev.vanadium.worldgen.SeamRandomState;
import dev.vanadium.worldgen.structure.FoldedStarts;
import dev.vanadium.worldgen.structure.StructureMargins;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** {@link net.minecraft.server.level.ChunkMap} calls this right after it makes the RandomState of a level. */
@Mixin(ChunkGenerator.class)
public abstract class ChunkGeneratorMixin {
	@Inject(method = "createState", at = @At("HEAD"))
	private void vanadium$enableSeams(
		HolderLookup<StructureSet> structureSets,
		RandomState randomState,
		long legacyLevelSeed,
		CallbackInfoReturnable<ChunkGeneratorStructureState> cir
	) {
		if ((Object) this instanceof NoiseBasedChunkGenerator generator && SeamLayout.isNether(generator)) {
			// The server makes the overworld first. A cube Nether beside a world without a cube gets the smallest cube.
			SeamLayout overworld = SeamLayout.ofServerLevel(Level.OVERWORLD);
			SeamLayout layout = SeamLayout.nether(overworld != null ? overworld : new SeamLayout(CubeSettings.DEFAULT.diameterChunks()));
			((CubeSettings.Holder) (Object) generator).vanadium$setLayout(layout);
			((SeamRandomState) (Object) randomState).vanadium$enableSeams(layout);
		} else if ((Object) this instanceof NoiseBasedChunkGenerator generator && generator.generatorSettings().is(VanadiumMod.SEAM_SETTINGS)) {
			CubeSettings settings = CubeSettings.of(generator);
			var holder = (CubeSettings.Holder) (Object) generator;
			var planet = holder.vanadium$planet();
			if (planet == null) CubePlanetMath.setEdgeRounding(settings.edgeRounding());
			SeamLayout layout = planet == null ? SeamLayout.of(settings) : SeamLayout.planet(settings, planet);
			holder.vanadium$setLayout(layout);
			SeamRandomState.setUp(randomState, settings, layout, generator.generatorSettings().value(), generator.getBiomeSource());
		}
	}

	@Inject(method = "createState", at = @At("RETURN"))
	private void vanadium$registerMargins(
		HolderLookup<StructureSet> structureSets,
		RandomState randomState,
		long legacyLevelSeed,
		CallbackInfoReturnable<ChunkGeneratorStructureState> cir
	) {
		if ((Object) this instanceof NoiseBasedChunkGenerator generator && SeamLayout.isSeam(generator)) {
			StructureMargins.register(cir.getReturnValue(), SeamLayout.of(generator));
		}
	}

	/** After the starts of a chunk, the starts of other faces that fold over an edge into it. */
	@Inject(method = "createStructures", at = @At("TAIL"))
	private void vanadium$foldStarts(
		RegistryAccess registries,
		ChunkGeneratorStructureState state,
		StructureManager structureManager,
		ChunkAccess centerChunk,
		StructureTemplateManager templates,
		ResourceKey<Level> level,
		CallbackInfo ci
	) {
		if ((Object) this instanceof NoiseBasedChunkGenerator generator && SeamLayout.isSeam(generator)) {
			FoldedStarts.addTo(generator, registries, state, structureManager, centerChunk, templates, level);
		}
	}
}
