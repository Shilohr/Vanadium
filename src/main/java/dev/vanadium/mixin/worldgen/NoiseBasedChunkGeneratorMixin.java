package dev.vanadium.mixin.worldgen;

import com.google.common.base.Suppliers;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dev.vanadium.VanadiumMod;
import dev.vanadium.core.CoreCavern;
import dev.vanadium.worldgen.SeamAquifer;
import dev.vanadium.space.simulation.BodyDefinition;
import dev.vanadium.worldgen.CubeSettings;
import dev.vanadium.worldgen.FlatLayers;
import dev.vanadium.worldgen.structure.SeamFold;
import dev.vanadium.cube.SeamLayout;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.levelgen.NoiseColumn;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseSettings;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.SpawnTargetPoint;
import net.minecraft.world.level.levelgen.densityfunction.DensitySamplerSet;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import net.minecraft.server.level.WorldGenRegion;
import org.jspecify.annotations.Nullable;

import java.util.EnumSet;
import java.util.Set;
import net.minecraft.core.Holder;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.levelgen.blending.Blender;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * Outside its wedge, a face region is first filled with the real cube terrain, so that surface rules, aquifers and
 * carvers near the wedge wall see the same neighbors as in the cube. When the terrain step is done, that space is
 * cleared, because it belongs to other faces.
 */
@Mixin(NoiseBasedChunkGenerator.class)
public abstract class NoiseBasedChunkGeneratorMixin implements CubeSettings.Holder, dev.vanadium.space.simulation.SystemDefinition.Holder {
	private static final String TERRAIN = "buildTerrain(Lnet/minecraft/world/level/chunk/ChunkAccess;"
		+ "Lnet/minecraft/world/level/levelgen/blending/Blender;Lnet/minecraft/world/level/levelgen/RandomState;"
		+ "Lnet/minecraft/world/level/StructureManager;Lnet/minecraft/server/level/WorldGenRegion;Ljava/util/Set;)Ljava/util/concurrent/CompletableFuture;";

	@Shadow
	@Final
	@Mutable
	public static MapCodec<NoiseBasedChunkGenerator> CODEC;

	@Unique
	private @Nullable CubeSettings vanadium$settings;

	@Unique private Map<String, CubeSettings> vanadium$planetWorlds = Map.of();
	@Unique private @Nullable BodyDefinition vanadium$planet;

	@Override public Map<String, CubeSettings> vanadium$planetWorlds() { return vanadium$planetWorlds; }
	@Override public void vanadium$setPlanetWorlds(Map<String, CubeSettings> worlds) { vanadium$planetWorlds = Map.copyOf(worlds); }
	@Override public @Nullable BodyDefinition vanadium$planet() { return vanadium$planet; }
	@Override public void vanadium$setPlanet(BodyDefinition body) { vanadium$planet = body; }

	@Unique
	private dev.vanadium.space.simulation.@Nullable SystemDefinition vanadium$solarSystem;

	@Override
	public dev.vanadium.space.simulation.SystemDefinition vanadium$solarSystem() { return vanadium$solarSystem; }

	@Override
	public void vanadium$setSolarSystem(dev.vanadium.space.simulation.SystemDefinition system) { vanadium$solarSystem = system; }

	@Unique
	private volatile @Nullable SeamLayout vanadium$layout;

	/** The noise column of the overworld cube, lowered under a deep core, or null to compute it again. */
	@Unique
	private volatile @Nullable NoiseSettings vanadium$column;

	/**
	 * The vanilla codec, with the cube settings as an optional field. The chunk generator registry takes the codec
	 * from this field after the class is initialized, so the registry gets this one.
	 */
	@Inject(method = "<clinit>", at = @At("TAIL"))
	private static void vanadium$codecWithSettings(CallbackInfo ci) {
		CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
			BiomeSource.CODEC.fieldOf("biome_source").forGetter(ChunkGenerator::getBiomeSource),
			NoiseGeneratorSettings.CODEC.fieldOf("settings").forGetter(NoiseBasedChunkGenerator::generatorSettings),
			CubeSettings.CODEC.optionalFieldOf("vanadium_worlds").forGetter(g -> Optional.ofNullable(((CubeSettings.Holder) (Object) g).vanadium$settings())),
			CubeSettings.CODEC.optionalFieldOf("cubism").forGetter(g -> Optional.empty()),
			dev.vanadium.space.simulation.SystemDefinition.CODEC.optionalFieldOf("vanadium_solar_system")
				.forGetter(g -> Optional.ofNullable(((dev.vanadium.space.simulation.SystemDefinition.Holder) (Object) g).vanadium$solarSystem())),
			Codec.unboundedMap(Codec.STRING, CubeSettings.CODEC).optionalFieldOf("vanadium_planet_worlds", Map.of())
				.forGetter(g -> ((CubeSettings.Holder) (Object) g).vanadium$planetWorlds())
		).apply(i, i.stable((biomes, settings, cube, legacy, solar, planets) -> {
			if (cube.isPresent() && legacy.isPresent() && !cube.equals(legacy)) {
				throw new IllegalArgumentException("Conflicting Cubism and Vanadium generator settings");
			}
			NoiseBasedChunkGenerator generator = new NoiseBasedChunkGenerator(biomes, settings);
			((CubeSettings.Holder) (Object) generator).vanadium$setSettings(cube.or(() -> legacy).orElse(null));
			((CubeSettings.Holder) (Object) generator).vanadium$setPlanetWorlds(planets);
			((dev.vanadium.space.simulation.SystemDefinition.Holder) (Object) generator).vanadium$setSolarSystem(solar.orElse(null));
			return generator;
		})));
	}

	@Override
	public @Nullable CubeSettings vanadium$settings() {
		return this.vanadium$settings;
	}

	@Override
	public void vanadium$setSettings(@Nullable CubeSettings settings) {
		this.vanadium$settings = settings;
		this.vanadium$column = null;
	}

	/**
	 * Under a core deeper than the default column, terrain noise starts as low as the column of the world, which the
	 * dimension type of its layers sets. The cube keeps its noise settings, by which the mod finds the cube.
	 */
	@ModifyExpressionValue(
		method = {"getBaseColumn", TERRAIN, "getGenDepth", "getMinY"},
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/NoiseGeneratorSettings;noiseSettings()Lnet/minecraft/world/level/levelgen/NoiseSettings;")
	)
	private NoiseSettings vanadium$deepColumn(NoiseSettings original) {
		NoiseSettings column = this.vanadium$column;
		if (column == null) {
			CubeSettings settings = this.vanadium$settings;
			int minY = settings == null || !((NoiseBasedChunkGenerator) (Object) this).generatorSettings().is(VanadiumMod.SEAM_SETTINGS)
				? original.minY()
				: Math.min(original.minY(), settings.columnMinY());
			column = minY == original.minY() ? original : NoiseSettings.create(minY, original.height() + original.minY() - minY);
			this.vanadium$column = column;
		}
		return column;
	}

	/** A chunk fills its terrain from its {@link SeamLayout#generationFloor}. The noise under it was wasted work. */
	@ModifyExpressionValue(
		method = TERRAIN,
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/NoiseSettings;clampToHeightAccessor(Lnet/minecraft/world/level/LevelHeightAccessor;)Lnet/minecraft/world/level/levelgen/NoiseSettings;")
	)
	private NoiseSettings vanadium$fromWedgeFloor(NoiseSettings column, @Local(argsOnly = true) ChunkAccess chunk) {
		SeamLayout layout = SeamLayout.of((NoiseBasedChunkGenerator) (Object) this);
		int minY = layout == null ? Integer.MIN_VALUE : layout.generationFloor(chunk.getPos());
		if (minY <= column.minY()) {
			return column;
		}
		return new NoiseSettings(minY, Math.max(0, column.minY() + column.height() - minY));
	}

	@Override
	public @Nullable SeamLayout vanadium$layout() {
		return this.vanadium$layout;
	}

	@Override
	public void vanadium$setLayout(@Nullable SeamLayout layout) {
		this.vanadium$layout = layout;
	}

	@Shadow
	@Final
	@Mutable
	private Supplier<Aquifer.FluidPicker> globalFluidPicker;

	/**
	 * The vanilla sea is flat in each face frame. Next to an edge the rounded ground sinks under it, and the flat sea
	 * stops at the diagonal as a wall of water. In a seam world, the sea level of a column follows the rounded cube.
	 * The settings and the layout are known only when the first chunk generates, so the choice is made then.
	 * <p>
	 * Vanilla floods everything under storage Y -54 with lava, but the cube has its whole crust over the bedrock, so
	 * that would be the whole deep. In the overworld, lava lies only as a sea over the bedrock cube, away from its edges.
	 * Elsewhere the deep has the water rule of the sea, like the caves above -54 in vanilla. The rule reads the cube
	 * position, so a position that two faces can see gets the same answer from both.
	 */
	@Inject(method = "<init>", at = @At("TAIL"))
	private void vanadium$roundedSea(CallbackInfo ci) {
		Supplier<Aquifer.FluidPicker> vanilla = this.globalFluidPicker;
		this.globalFluidPicker = Suppliers.memoize(() -> {
			Aquifer.FluidPicker picker = vanilla.get();
			NoiseBasedChunkGenerator generator = (NoiseBasedChunkGenerator) (Object) this;
			SeamLayout layout = SeamLayout.of(generator);
			if (layout == null) {
				return picker;
			}
			int seaLevel = generator.generatorSettings().value().seaLevel();
			BlockState fluid = generator.generatorSettings().value().defaultFluid();
			return new SeamAquifer.Sea(layout, seaLevel, fluid, picker);
		});
	}

	/**
	 * Vanilla searches up to 2048 blocks from the origin for land, which leads into other face regions and the space
	 * between wedges. Here the search stays near the center of the spawn face, away from the mountain rims of the
	 * edges. The fitness is the vanilla one.
	 */
	@WrapOperation(
		method = "getOrigin",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/NoiseSpawnFinder;findSpawnPosition(Ljava/util/List;Lnet/minecraft/world/level/levelgen/densityfunction/DensitySamplerSet;)Lnet/minecraft/core/BlockPos;")
	)
	private BlockPos vanadium$spawnOnTopFace(List<SpawnTargetPoint> targets, DensitySamplerSet samplers, Operation<BlockPos> original) {
		SeamLayout layout = SeamLayout.of((NoiseBasedChunkGenerator) (Object) this);
		if (layout == null) {
			return original.call(targets, samplers);
		}
		// Past Huge, the search stays near the face center: a Planetary face has a billion candidate columns.
		int limit = Math.min(layout.radius / 2, 1024);
		int offset = layout.offsetX(CubeSettings.of((ChunkGenerator) (Object) this).spawnFaceIndex());
		BlockPos best = new BlockPos(offset, 0, 0);
		long bestFitness = Long.MAX_VALUE;
		for (int x = -limit; x <= limit; x += 16) {
			for (int z = -limit; z <= limit; z += 16) {
				long fitness = Long.MAX_VALUE;
				for (SpawnTargetPoint target : targets) {
					fitness = Math.min(fitness, target.sampleFitness(samplers, offset + x, 0, z));
				}
				fitness = fitness * 2048L * 2048L + (long) x * x + (long) z * z;
				if (fitness < bestFitness) {
					bestFitness = fitness;
					best = new BlockPos(offset + x, 0, z);
				}
			}
		}
		return best;
	}

	/**
	 * A structure is laid out on the flat plane of its face, and the plane past an edge is folded onto the neighbor
	 * face (see {@link SeamFold}). The ground of that part is the ground of the neighbor face at the folded column.
	 */
	@WrapMethod(method = "getBaseColumn")
	private NoiseColumn vanadium$foldedColumn(int x, int z, LevelHeightAccessor heights, RandomState randomState, Operation<NoiseColumn> original) {
		SeamLayout layout = SeamLayout.of((NoiseBasedChunkGenerator) (Object) this);
		SeamFold.Fold fold = layout == null ? null : layout.foldOfColumn(x, z);
		return fold == null ? original.call(x, z, heights, randomState)
			: original.call(fold.x(x, z), fold.z(x, z), heights, randomState);
	}

	/** Space and the chunks past every face region have no terrain, see {@code SpaceChunksMixin}. */
	@Inject(method = TERRAIN, at = @At("HEAD"), cancellable = true)
	private void vanadium$noTerrainInEmptyChunks(
		ChunkAccess chunk, Blender blender, RandomState randomState, StructureManager structureManager,
		@Nullable WorldGenRegion carverRegion, Set<Holder<Biome>> possibleBiomes, CallbackInfoReturnable<CompletableFuture<ChunkAccess>> cir
	) {
		SeamLayout layout = SeamLayout.of((NoiseBasedChunkGenerator) (Object) this);
		if (layout == null) return;
		if (!layout.emptyChunk(chunk.getPos())) {
			FlatLayers flat = layout.flat();
			if (flat == null) return;
			fillFlat(chunk, layout, flat);
		}
		cir.setReturnValue(CompletableFuture.completedFuture(chunk));
	}

	@Inject(method = "spawnOriginalMobs", at = @At("HEAD"), cancellable = true)
	private void vanadium$noMobsInEmptyChunks(WorldGenRegion region, CallbackInfo ci) {
		SeamLayout layout = SeamLayout.of((NoiseBasedChunkGenerator) (Object) this);
		if (layout != null && layout.emptyChunk(region.getCenter())) {
			ci.cancel();
		}
	}

	@ModifyReturnValue(method = TERRAIN, at = @At("RETURN"))
	private CompletableFuture<ChunkAccess> vanadium$clearOutsideWedge(CompletableFuture<ChunkAccess> future) {
		SeamLayout layout = SeamLayout.of((NoiseBasedChunkGenerator) (Object) this);
		if (layout == null) {
			return future;
		}
		return future.thenApply(chunk -> {
			clearOutsideWedge(chunk, layout);
			return chunk;
		});
	}

	/** Flat worlds skip noise and carving. Clip each column before computing depth and prime the heightmaps once. */
	private static void fillFlat(ChunkAccess chunk, SeamLayout layout, FlatLayers flat) {
		int minX = chunk.getPos().getMinBlockX();
		int minZ = chunk.getPos().getMinBlockZ();
		for (int x = 0; x < 16; x++) {
			for (int z = 0; z < 16; z++) {
				int bottom = wedgeBottom(chunk, layout, minX + x, minZ + z);
				for (int y = chunk.getMinY(); y <= chunk.getMaxY(); y++) {
					LevelChunkSection section = chunk.getSection(chunk.getSectionIndex(y));
					BlockState state = y < bottom ? Blocks.AIR.defaultBlockState()
						: flat.at(layout.depthAt(minX + x, y, minZ + z), layout.deepslateDepth, layout.coreDepth - CoreCavern.BEDROCK_TOP);
					if (section.getBlockState(x, y & 15, z) != state) {
						section.setBlockState(x, y & 15, z, state, false);
					}
				}
			}
		}
		rebuildHeightmaps(chunk);
	}

	private static void rebuildHeightmaps(ChunkAccess chunk) {
		EnumSet<Heightmap.Types> types = EnumSet.of(Heightmap.Types.WORLD_SURFACE_WG, Heightmap.Types.OCEAN_FLOOR_WG);
		for (var entry : chunk.getHeightmaps()) {
			types.add(entry.getKey());
			chunk.setHeightmap(entry.getKey(), new long[entry.getValue().getRawData().length]);
		}
		Heightmap.primeHeightmaps(chunk, types);
	}

	/**
	 * The lowest storage Y of a column inside its wedge, or the top of the chunk. The wedge widens upward, so a column
	 * is outside up to some height and inside above it. That height is about the distance from the face middle, and the
	 * wedge test settles the ties of the diagonal.
	 */
	private static int wedgeBottom(ChunkAccess chunk, SeamLayout layout, int x, int z) {
		if (!layout.inRegion(x, z)) {
			return chunk.getMaxY() + 1;
		}
		int across = Math.max(Math.abs(x - layout.offsetX(layout.faceIndexAt(x))), Math.abs(z));
		int y = Math.clamp(layout.centerY + across, chunk.getMinY(), chunk.getMaxY() + 1);
		while (y > chunk.getMinY() && layout.insideWedge(x, y - 1, z)) {
			y--;
		}
		while (y <= chunk.getMaxY() && !layout.insideWedge(x, y, z)) {
			y++;
		}
		return y;
	}

	private static void clearOutsideWedge(ChunkAccess chunk, SeamLayout layout) {
		BlockState air = Blocks.AIR.defaultBlockState();
		int minX = chunk.getPos().getMinBlockX();
		int minZ = chunk.getPos().getMinBlockZ();
		boolean changed = false;
		for (int x = 0; x < 16; x++) {
			for (int z = 0; z < 16; z++) {
				int wedgeBottom = wedgeBottom(chunk, layout, minX + x, minZ + z);
				for (int y = chunk.getMinY(); y < wedgeBottom; y++) {
					LevelChunkSection section = chunk.getSection(chunk.getSectionIndex(y));
					if (section.hasOnlyAir()) {
						y |= 15;
						continue;
					}
					if (!section.getBlockState(x, y & 15, z).isAir()) {
						section.setBlockState(x, y & 15, z, air, false);
						changed = true;
					}
				}
			}
		}
		if (changed) {
			rebuildHeightmaps(chunk);
		}
	}
}
