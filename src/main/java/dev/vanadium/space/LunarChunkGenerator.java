package dev.vanadium.space;

import com.mojang.serialization.MapCodec;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dev.vanadium.cube.SeamLayout;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.NoiseColumn;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/** A compact crust works even on moons smaller than a vanilla terrain column. */
public final class LunarChunkGenerator extends ChunkGenerator {
	public static final MapCodec<LunarChunkGenerator> CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
		Biome.CODEC.fieldOf("biome").forGetter(g -> g.biome),
		Codec.INT.optionalFieldOf("planet_radius", 0).forGetter(g -> g.planetRadius),
		Codec.INT.optionalFieldOf("planet_rounding", 16).forGetter(g -> g.planetRounding),
		Codec.LONG.optionalFieldOf("lunar_seed", 0L).forGetter(g -> g.seed),
		LunarOrbit.CODEC.optionalFieldOf("moon").forGetter(g -> g.planetRadius == 0 ? Optional.empty() : Optional.of(g.system.moonOrbit()))
	).apply(i, LunarChunkGenerator::new));
	private final Holder<Biome> biome;
	private int planetRadius, planetRounding;
	private long seed;
	private CelestialSystem system;
	private SeamLayout layout;

	public LunarChunkGenerator(Holder<Biome> biome, int radius, int rounding, long seed) {
		this(biome, radius, rounding, seed, Optional.empty());
	}

	private LunarChunkGenerator(Holder<Biome> biome, int radius, int rounding, long seed, Optional<LunarOrbit> moon) {
		super(new FixedBiomeSource(biome));
		this.biome = biome;
		this.planetRadius = radius;
		this.planetRounding = rounding;
		this.seed = seed;
		int r = Math.max(15, radius == 0 ? 192 : radius);
		system = new CelestialSystem(r, rounding, seed, CelestialSystem.YEAR_DAYS, CelestialSystem.PHASE_DAYS,
			moon.orElseGet(() -> radius == 0 ? LunarOrbit.fit(r, rounding) : LunarOrbit.legacy(r, rounding)));
		layout = SeamLayout.moon(system.moonRadius, system.moonRounding);
	}

	public void configure(CelestialSystem celestial) {
		if (planetRadius != 0 && (planetRadius != celestial.planetRadius || planetRounding != celestial.planetRounding
			|| seed != celestial.seed || system.moonRadius != celestial.moonRadius || system.moonRounding != celestial.moonRounding))
			throw new IllegalStateException("Saved lunar terrain dimensions disagree with celestial settings");
		planetRadius = celestial.planetRadius;
		planetRounding = celestial.planetRounding;
		seed = celestial.seed;
		system = celestial;
		layout = SeamLayout.moon(system.moonRadius, system.moonRounding);
	}

	public SeamLayout layout() { return layout; }
	public CelestialSystem system() { return system; }
	@Override protected MapCodec<? extends ChunkGenerator> codec() { return CODEC; }
	@Override public int getGenDepth() { return 384; }
	@Override public int getMinY() { return -64; }
	@Override public int getSeaLevel() { return -64; }
	@Override public void spawnOriginalMobs(WorldGenRegion region) {}
	@Override public void applyBiomeDecoration(WorldGenLevel level, ChunkAccess chunk, StructureManager structures) {}

	private BlockState state(int x, int y, int z) {
		if (!layout.inRegion(x, z)) return Blocks.AIR.defaultBlockState();
		int face = layout.faceIndexAt(x);
		Vec3 p = layout.cubeOffset(face, x + 0.5, y + 0.5, z + 0.5);
		double up = y - layout.centerY;
		if (up < Math.max(Math.abs(x - layout.offsetX(face)), Math.abs(z))) return Blocks.AIR.defaultBlockState();
		if (Math.max(Math.abs(p.x), Math.max(Math.abs(p.y), Math.abs(p.z))) < layout.innerBedrockRadius) return Blocks.BEDROCK.defaultBlockState();
		double d = LunarTerrain.density(system, p);
		return d > 0 ? Blocks.AIR.defaultBlockState()
			: d > -3 ? Blocks.ANDESITE.defaultBlockState() : Blocks.STONE.defaultBlockState();
	}

	@Override
	public CompletableFuture<ChunkAccess> buildTerrain(ChunkAccess chunk, Blender blender, RandomState random,
			StructureManager structures, BiomeManager biomes, WorldGenRegion region, Set<Holder<Biome>> features) {
		if (!layout.emptyChunk(chunk.getPos())) {
			BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
			for (int x = chunk.getPos().getMinBlockX(); x <= chunk.getPos().getMaxBlockX(); x++) {
				for (int z = chunk.getPos().getMinBlockZ(); z <= chunk.getPos().getMaxBlockZ(); z++) {
					int floor = Math.max(getMinY(), layout.centerY + Math.max(Math.abs(x - layout.offsetX(layout.faceIndexAt(x))), Math.abs(z)));
					int top = Math.min(319, layout.surfaceY + 16);
					for (int y = floor; y <= top; y++) {
						BlockState state = state(x, y, z);
						if (!state.isAir()) chunk.setBlockState(pos.set(x, y, z), state, 0);
					}
				}
			}
		}
		Heightmap.primeHeightmaps(chunk, Set.of(Heightmap.Types.WORLD_SURFACE_WG, Heightmap.Types.OCEAN_FLOOR_WG));
		return CompletableFuture.completedFuture(chunk);
	}

	@Override public int getBaseHeight(int x, int z, Heightmap.Types type, LevelHeightAccessor level, RandomState random) {
		for (int y = Math.min(level.getMaxY(), 319); y >= Math.max(level.getMinY(), -64); y--) {
			if (!state(x, y, z).isAir()) return y + 1;
		}
		return level.getMinY();
	}

	@Override public NoiseColumn getBaseColumn(int x, int z, LevelHeightAccessor level, RandomState random) {
		BlockState[] states = new BlockState[getGenDepth()];
		for (int i = 0; i < states.length; i++) states[i] = state(x, i + getMinY(), z);
		return new NoiseColumn(getMinY(), states);
	}
	@Override public void addDebugScreenInfo(List<String> lines, RandomState random, BlockPos pos, SamplerContext context) {
		lines.add("Moon: " + system.moonRadius * 2 + " blocks, 1/6 gravity");
	}
}
