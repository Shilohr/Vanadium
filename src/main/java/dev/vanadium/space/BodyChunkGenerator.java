package dev.vanadium.space;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dev.vanadium.cube.CubePlanetMath;
import dev.vanadium.cube.SeamLayout;
import dev.vanadium.space.simulation.BodyDefinition;
import dev.vanadium.space.simulation.SimulationJson;
import dev.vanadium.terrain.LegacyTerrainLayout;
import dev.vanadium.terrain.TerrainAddress.Cell;
import dev.vanadium.terrain.TerrainEnvelope;
import dev.vanadium.terrain.TerrainFrame;
import dev.vanadium.terrain.TerrainStorage;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.levelgen.NoiseColumn;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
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

/** A terrain container's shape never changes. Impacts allocate a new container with inherited material. */
public final class BodyChunkGenerator extends ChunkGenerator {
	public static final MapCodec<BodyChunkGenerator> CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
		Biome.CODEC.fieldOf("biome").forGetter(g -> g.biome),
		Codec.STRING.fieldOf("body").forGetter(g -> SimulationJson.writeBody(g.definition)),
		Level.RESOURCE_KEY_CODEC.optionalFieldOf("page_bank").forGetter(g -> g.pageBank)
	).apply(i, (biome, body, bank) -> new BodyChunkGenerator(biome, SimulationJson.readBody(body), bank)));
	private final Holder<Biome> biome;
	public final BodyDefinition definition;
	private final SeamLayout layout;
	private final Optional<ResourceKey<Level>> pageBank;
	private final TerrainFrame[] faces = new TerrainFrame[6];
	private SolarWorld world;

	public BodyChunkGenerator(Holder<Biome> biome, BodyDefinition definition) {
		this(biome, definition, Optional.empty());
	}

	BodyChunkGenerator(Holder<Biome> biome, BodyDefinition definition, Optional<ResourceKey<Level>> pageBank) {
		super(new FixedBiomeSource(biome));
		this.biome = biome;
		this.definition = definition;
		layout = SeamLayout.body(definition);
		this.pageBank = pageBank;
		var legacy = LegacyTerrainLayout.capture("body/" + definition.id(), layout);
		for (int i = 0; i < faces.length; i++) faces[i] = legacy.frame(i);
	}

	public void attach(SolarWorld world) { this.world = world; }
	public boolean isPageBank() { return pageBank.isPresent(); }
	public boolean inheritsTerrain() { return world != null && world.terrain().hasAncestors(definition.id()); }
	public TerrainLineage.SurfaceEstimate surfaceEstimate() {
		return world == null ? new TerrainLineage.SurfaceEstimate(definition, null, List.of())
			: world.terrain().surfaceEstimate(definition.id(), new java.util.HashMap<>());
	}
	ResourceKey<Level> dimension() { return pageBank.orElseGet(() -> SolarWorld.dimension(definition.id())); }
	public SeamLayout layout() { return layout; }
	@Override protected MapCodec<? extends ChunkGenerator> codec() { return CODEC; }
	@Override public int getGenDepth() { return 384; }
	@Override public int getMinY() { return -64; }
	@Override public int getSeaLevel() { return definition.atmosphere() ? 64 : -64; }
	@Override public void spawnOriginalMobs(WorldGenRegion region) {}
	@Override public void applyBiomeDecoration(WorldGenLevel level, ChunkAccess chunk, StructureManager structures) {}

	@Override public CompletableFuture<ChunkAccess> createStructures(net.minecraft.core.HolderGetter.Provider registries,
			net.minecraft.world.level.chunk.ChunkGeneratorStructureState state, StructureManager manager, ChunkAccess chunk,
			net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager templates,
			net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> level) {
		if ((world == null || !world.terrain().createStructureStarts(definition.id(), level, chunk)) && !isPageBank())
			return super.createStructures(registries, state, manager, chunk, templates, level);
		return CompletableFuture.completedFuture(chunk);
	}

	public static double height(BodyDefinition body, Vec3 p) {
		double frequency = 12 / body.radius();
		double phase = (body.seed() & 0xffff) * 0.001;
		return Math.min(body.radius() * 0.06, 5) * (Math.sin(p.x * frequency + phase)
			* Math.cos(p.z * frequency - phase) + 0.35 * Math.sin(p.y * frequency * 1.7));
	}

	public static BlockState material(BodyDefinition body, Vec3 p) {
		double distance = CubePlanetMath.roundedCubeDistance(p.x, p.y, p.z, body.radius(), body.rounding());
		double surface = height(body, p);
		if (distance > surface) return body.atmosphere() && distance < -1 ? Blocks.WATER.defaultBlockState() : Blocks.AIR.defaultBlockState();
		return switch (body.material()) {
			case ICE -> (distance > surface - 2 ? Blocks.SNOW_BLOCK : Blocks.PACKED_ICE).defaultBlockState();
			case IRON -> (distance > surface - 2 ? Blocks.TUFF : Blocks.IRON_ORE).defaultBlockState();
			case TEMPERATE -> (distance > surface - 1 ? Blocks.GRASS_BLOCK : distance > surface - 4 ? Blocks.DIRT : Blocks.STONE).defaultBlockState();
			case STELLAR -> Blocks.LAVA.defaultBlockState();
			case ROCK -> (distance > surface - 3 ? Blocks.ANDESITE : Blocks.STONE).defaultBlockState();
		};
	}

	private TerrainLineage.Sample sample(Cell cell) {
		var p = new Vec3(cell.x(), cell.y(), cell.z());
		return world == null ? new TerrainLineage.Sample(material(definition, p), null) : world.terrain().sample(definition.id(), p);
	}

	private record Column(TerrainFrame frame, int low, int high) {}

	private List<Column> columns(int x, int z, int minY, int maxY) {
		if (!isPageBank()) {
			if (!layout.inRegion(x, z)) return List.of();
			var frame = faces[layout.faceIndexAt(x)];
			int floor = layout.centerY + Math.max(Math.abs(x - frame.origin().getX()), Math.abs(z));
			int ceiling = (int) Math.min(maxY, layout.centerY + Math.ceil(definition.radius()) + TerrainEnvelope.CRUST_MARGIN);
			return floor > ceiling ? List.of() : List.of(new Column(frame, Math.max(minY, floor), ceiling));
		}
		var bindings = TerrainStorage.of(world.server()).bindings(dimension());
		if (bindings == null) throw new IllegalStateException("Page generation before binding publication: " + dimension());
		var owner = bindings.pageFrameAt(dimension(), x, z);
		if (owner == null) return List.of();
		var frame = owner.coordinates();
		var oriented = frame.face().fromLocal(frame.local(new BlockPos(x, frame.origin().getY(), z)));
		long ceiling = bindings.generation().ceiling(oriented.x(), oriented.z());
		return bindings.skyBands(frame.face(), oriented.x(), oriented.z()).stream()
			.filter(b -> b.frame() == owner && b.bottom() <= ceiling)
			.map(b -> new Column(frame, Math.max(minY, b.minY()), (int) Math.min(maxY, b.minY() + Math.min(b.top(), ceiling) - b.bottom())))
			.toList();
	}

	@FunctionalInterface
	interface Voxel { void accept(BlockPos pos, Cell cell, TerrainFrame frame); }

	void visit(ChunkPos chunk, int minY, int maxY, Voxel visitor) {
		var pos = new BlockPos.MutableBlockPos();
		for (int x = chunk.getMinBlockX(); x <= chunk.getMaxBlockX(); x++) for (int z = chunk.getMinBlockZ(); z <= chunk.getMaxBlockZ(); z++) {
			for (var column : columns(x, z, minY, maxY)) for (int y = column.low; y <= column.high; y++) {
				pos.set(x, y, z);
				visitor.accept(pos, column.frame.local(pos), column.frame);
			}
		}
	}

	@Override public CompletableFuture<ChunkAccess> buildTerrain(ChunkAccess chunk, Blender blender, RandomState random,
			StructureManager structures, WorldGenRegion region, Set<Holder<Biome>> features) {
		var ready = world == null ? CompletableFuture.<Void>completedFuture(null)
			: world.terrain().prepare(this, chunk.getPos(), chunk.getMinY(), chunk.getMaxY());
		return ready.thenApply(ignored -> buildTerrain(chunk));
	}

	private ChunkAccess buildTerrain(ChunkAccess chunk) {
		var blocks = new java.util.ArrayList<TerrainLineage.Pending<net.minecraft.world.level.block.Block>>();
		var fluids = new java.util.ArrayList<TerrainLineage.Pending<net.minecraft.world.level.material.Fluid>>();
		visit(chunk.getPos(), chunk.getMinY(), chunk.getMaxY(), (pos, cell, frame) -> {
			var sample = sample(cell);
			var state = sample.state();
			if (!state.isAir()) chunk.setBlockState(pos, state, 0);
			// Old face strips share boundary geometry. Only one voxel receives the payload and scheduled work.
			if (sample.data() == null && sample.blocks().isEmpty() && sample.fluids().isEmpty()) return;
			if (dev.vanadium.terrain.TerrainFace.owner(cell) != frame.face()) return;
			inheritTicks(sample.blocks(), blocks, pos);
			inheritTicks(sample.fluids(), fluids, pos);
			if (state.hasBlockEntity() && sample.data() != null) {
				var data = sample.data().copy();
				data.putInt("x", pos.getX()); data.putInt("y", pos.getY()); data.putInt("z", pos.getZ());
				chunk.setBlockEntityNbt(data);
			}
		});
		installTicks(blocks, chunk.getBlockTicks());
		installTicks(fluids, chunk.getFluidTicks());
		Heightmap.primeHeightmaps(chunk, Set.of(Heightmap.Types.WORLD_SURFACE_WG, Heightmap.Types.OCEAN_FLOOR_WG));
		return chunk;
	}

	private static <T> void inheritTicks(List<TerrainLineage.Pending<T>> source, List<TerrainLineage.Pending<T>> target, BlockPos pos) {
		for (var pending : source) {
			var tick = pending.tick();
			target.add(new TerrainLineage.Pending<>(TerrainTickOrder.relocate(tick, pos, tick.delay()),
				pending.source(), pending.chunk(), pending.order()));
		}
	}

	@SuppressWarnings("unchecked")
	private static <T> void installTicks(List<TerrainLineage.Pending<T>> ticks, net.minecraft.world.ticks.TickContainerAccess<T> target) {
		// New records carry their actual order into the active queue. Old saves only have
		// the serialized order within each source chunk; keep that order as vanilla's fallback.
		ticks.sort(java.util.Comparator.<TerrainLineage.Pending<T>, String>comparing(TerrainLineage.Pending::source)
			.thenComparingLong(TerrainLineage.Pending::chunk).thenComparingInt(TerrainLineage.Pending::order));
		for (var pending : ticks)
			((dev.vanadium.mixin.space.ProtoChunkTicksAccessor<T>) target).vanadium$scheduleSaved(pending.tick());
	}

	@Override public int getFirstFreeHeight(int x, int z, Heightmap.Types type, LevelHeightAccessor level, RandomState random) {
		var columns = columns(x, z, level.getMinY(), level.getMaxY());
		for (var column : columns.reversed()) for (int y = column.high; y >= column.low; y--)
			if (type.isOpaque().test(sample(column.frame.local(new BlockPos(x, y, z))).state())) return y + 1;
		return level.getMinY();
	}
	@Override public NoiseColumn getBaseColumn(int x, int z, LevelHeightAccessor level, RandomState random) {
		NoiseColumn result = new NoiseColumn(level.getMinY(), level.getHeight());
		for (var column : columns(x, z, level.getMinY(), level.getMaxY())) for (int y = column.low; y <= column.high; y++) {
			BlockState state = sample(column.frame.local(new BlockPos(x, y, z))).state();
			if (state.isAir()) continue;
			if (state.getFluidState().isEmpty() || Heightmap.Types.OCEAN_FLOOR_WG.isOpaque().test(state)) result.setSolid(y);
			else result.setFluid(y, state);
		}
		return result;
	}
	@Override public void addDebugScreenInfo(java.util.function.BiConsumer<String, String> lines, RandomState random, BlockPos pos, SamplerContext context) {
		lines.accept(definition.name(), definition.id());
	}
}
