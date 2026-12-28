package dev.vanadium.worldgen.structure;

import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.ServerPacksSource;
import net.minecraft.server.packs.resources.FallbackResourceManager;
import net.minecraft.util.datafix.DataFixers;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;
import net.minecraft.world.level.levelgen.synth.NormalNoise;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import net.minecraft.world.level.storage.LevelStorageSource;
import dev.vanadium.cube.SeamLayout;
import dev.vanadium.worldgen.CubeSettings;
import dev.vanadium.worldgen.SeamRandomState;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.stream.Stream;

/**
 * Tells whether a structure set really generates a structure in a chunk of a cube world, by running the generator of
 * the world on that chunk. The Customize map finds a place from the placement and the biome only. The terrain, the
 * edges and the wedge of a face decide the rest, and only the generator knows them.
 *
 * <p>The verifier has its own noise state with seams, as the server makes it, so its answers are those of a world with
 * the same settings and seed. The code that it runs reads the layout from {@link SeamLayout#active()}, which the
 * verifier sets for its own thread, so searches of different sizes can run at the same time.
 */
public final class StructureVerifier {
	private final SeamLayout layout;
	private final NoiseBasedChunkGenerator generator;
	private final ChunkGeneratorStructureState state;
	private final RegistryAccess registries;
	private final StructureTemplateManager templates;
	private final LevelHeightAccessor heights;

	public StructureVerifier(
		RegistryAccess registries, Holder<NoiseGeneratorSettings> settings, HolderGetter<NormalNoise> noises, MultiNoiseBiomeSource biomes,
		HolderLookup<StructureSet> sets, CubeSettings cube, long seed, StructureTemplateManager templates, LevelHeightAccessor heights
	) {
		this.layout = SeamLayout.preview(cube);
		this.registries = registries;
		this.templates = templates;
		this.heights = LevelHeightAccessor.create(cube.columnMinY(), heights.getMaxY() + 1 - cube.columnMinY());
		// SeamRandomState installs mutable climate rules on a biome source; each verifier owns its source.
		biomes = MultiNoiseBiomeSource.createFromList(((dev.vanadium.worldgen.CubeClimate.Source) biomes).vanadium$parameters());
		// The generator is new because it keeps the sea level of the first layout that it sees.
		this.generator = new NoiseBasedChunkGenerator(biomes, settings);
		((CubeSettings.Holder) (Object) this.generator).vanadium$setSettings(cube);
		((CubeSettings.Holder) (Object) this.generator).vanadium$setLayout(this.layout);
		RandomState random = RandomState.createForGenerator(noises, seed, this.generator, this.heights);
		SeamRandomState.setUp(random, cube, this.layout, settings.value(), biomes);
		this.state = ChunkGeneratorStructureState.createForNormal(random, seed, ChunkPos.ZERO, biomes, sets);
		StructureMargins.register(this.state, this.layout);
	}

	/** Templates from the vanilla data pack, for the structures that read them. */
	public static StructureTemplateManager templates(RegistryAccess registries) throws IOException {
		Path directory = Files.createTempDirectory("vanadium-verify");
		try (LevelStorageSource.LevelStorageAccess access = LevelStorageSource.createDefault(directory).createAccess("verify")) {
			FallbackResourceManager data = new FallbackResourceManager(PackType.SERVER_DATA, "minecraft");
			data.push(ServerPacksSource.createVanillaPackSource().fullResources());
			return new StructureTemplateManager(
				data,
				access, DataFixers.getDataFixer(), registries.lookupOrThrow(Registries.BLOCK)
			);
		} finally {
			try (Stream<Path> files = Files.walk(directory)) {
				files.sorted(Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
			}
		}
	}

	/** Whether the set makes a valid structure. Failures propagate to the preview's recoverable error state. */
	public boolean generates(Holder<StructureSet> set, int chunkX, int chunkZ) {
		return SeamLayout.withActive(this.layout, () -> {
			Climate.Sampler climate = this.state.randomState().createClimateSampler(SamplerContext.builder().enableCaches().build());
			return FoldedStarts.startOf(set, this.generator, this.registries, this.state, this.templates, Level.OVERWORLD, this.heights, climate, chunkX, chunkZ) != null;
		});
	}
}
