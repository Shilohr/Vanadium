package dev.vanadium.space;

import dev.vanadium.VanadiumMod;
import dev.vanadium.cube.SeamLayout;
import dev.vanadium.migration.DurableFiles;
import dev.vanadium.mixin.tracking.ChunkMapAccessor;
import dev.vanadium.space.simulation.BodyDefinition;
import dev.vanadium.space.simulation.ImpactEvent;
import dev.vanadium.space.simulation.OrbitalBody;
import dev.vanadium.terrain.TerrainAddress;
import dev.vanadium.terrain.TerrainAddress.Cell;
import dev.vanadium.terrain.TerrainFrame;
import dev.vanadium.terrain.TerrainResolver;
import dev.vanadium.terrain.TerrainStorage;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.ai.village.poi.PoiTypes;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;
import net.minecraft.world.level.chunk.storage.SerializableChunkData;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.ticks.SavedTick;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.List;
import java.util.ArrayList;
import java.util.Set;
import java.util.LinkedHashSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

/**
 * Immutable source terrain is kept in its original container. A deterministic fracture partition assigns
 * every source voxel to at most one remnant; a rigid voxel remesh preserves surviving blocks and inventories.
 * Material outside the new surface is crushed into the remnant's procedural crust, not duplicated as blocks.
 */
public final class TerrainLineage implements AutoCloseable {
	public record Pending<T>(SavedTick<T> tick, String source, long chunk, int order) {}
	public record Sample(BlockState state, CompoundTag data, List<Pending<Block>> blocks, List<Pending<Fluid>> fluids) {
		public Sample(BlockState state, CompoundTag data) { this(state, data, List.of(), List.of()); }
	}
	public record Location(String body, Vec3 local) {}
	private static volatile Sample air;
	private final SolarWorld world;
	private final Map<String, ImpactEvent> births = new HashMap<>(), deaths = new HashMap<>();
	private final Map<String, Remesh> remeshes = new HashMap<>();
	private final InheritedStructures structures = new InheritedStructures();
	private final Map<ResourceKey<Level>, Archive> archives = new HashMap<>();
	private final Map<ServerLevel, TerrainResolver> bindings = new HashMap<>();
	private final Map<String, Long> retirementClocks = new HashMap<>();
	private record SourceChunk(Archive archive, ChunkPos pos) {}
	private record Dependencies(Set<SourceChunk> chunks, Set<Location> placements) {
		Dependencies() { this(new LinkedHashSet<>(), new LinkedHashSet<>()); }
	}
	private static final ThreadLocal<Boolean> POLLING = ThreadLocal.withInitial(() -> false);

	/** Lazy so that pure ownership/layout queries do not bootstrap the block registry. */
	private static Sample air() {
		Sample sample = air;
		if (sample == null) air = sample = new Sample(Blocks.AIR.defaultBlockState(), null);
		return sample;
	}

	TerrainLineage(SolarWorld world) { this.world = world; }

	void readClocks(com.google.gson.JsonObject clocks) {
		if (clocks != null) clocks.entrySet().forEach(e -> retirementClocks.put(e.getKey(), e.getValue().getAsLong()));
	}

	synchronized com.google.gson.JsonObject clocks() {
		var result = new com.google.gson.JsonObject();
		retirementClocks.forEach(result::addProperty);
		return result;
	}

	synchronized void retire(ImpactEvent event, long gameTime) {
		if (event.keepsTerrain()) return;
		for (var source : event.sources()) retirementClocks.putIfAbsent(source.id(), gameTime);
	}

	/**
	 * Freeze the flushed region files before original-generation dependencies can
	 * write into the retired container. Separate RegionFile instances cache sector
	 * offsets: reading a live file through an old header can read reallocated data.
	 */
	synchronized void freezeSources() {
		for (String id : List.copyOf(deaths.keySet())) {
			freeze(id, SolarWorld.dimension(id));
			for (var bank : TerrainStorage.of(world.server()).pageContainers("body/" + id)) freeze(id, bank);
		}
	}

	private void freeze(String id, ResourceKey<Level> dimension) {
		var server = world.server();
		var root = server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT);
		var destination = archivePath(root, "terrain-retired", id, dimension);
		var access = (dev.vanadium.mixin.space.MinecraftServerAccessor) server;
		var source = access.vanadium$storage().getDimensionPath(dimension).resolve("region");
		try {
			if (java.nio.file.Files.isDirectory(destination)) {
				DurableFiles.forceAncestors(root, destination.getParent());
				return;
			}
			java.nio.file.Files.createDirectories(destination.getParent());
			var staging = destination.resolveSibling(destination.getFileName() + ".next-" + java.util.UUID.randomUUID());
			java.nio.file.Files.createDirectory(staging);
			if (!java.nio.file.Files.notExists(source)) try (var files = java.nio.file.Files.list(source)) {
				for (var file : files.filter(p -> p.getFileName().toString().endsWith(".mca")
					|| p.getFileName().toString().endsWith(".mcc")).toList()) {
					var target = staging.resolve(file.getFileName());
					java.nio.file.Files.copy(file, target);
					DurableFiles.forceFile(target);
				}
			}
			DurableFiles.forceDirectory(staging);
			java.nio.file.Files.move(staging, destination, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
			DurableFiles.forceAncestors(root, destination.getParent());
		} catch (IOException e) { throw new UncheckedIOException(e); }
	}

	private static java.nio.file.Path archivePath(java.nio.file.Path root, String kind, String id, ResourceKey<Level> dimension) {
		return dimension == SolarWorld.dimension(id) ? root.resolve("vanadium").resolve(kind).resolve(id)
			: root.resolve("vanadium").resolve(kind + "-pages").resolve(dimension.identifier().getNamespace()).resolve(dimension.identifier().getPath());
	}

	public synchronized void register(ImpactEvent event) {
		// A non-destructive ricochet keeps its terrain identities.
		if (event.keepsTerrain()) return;
		for (var source : event.sources()) deaths.put(source.id(), event);
		for (var output : event.remnants()) {
			births.put(output.id(), event);
			remeshes.put(output.id(), new Remesh(event, output));
		}
	}

	/** Rigid fragment cuts are along each source's local X, weighted by the represented remnant masses. */
	public static OrbitalBody owner(ImpactEvent event, BodyDefinition source, Vec3 local) {
		double total = event.remnants().stream().mapToDouble(OrbitalBody::mass).sum();
		double fraction = Math.clamp((local.x / source.radius() + 1) * 0.5, 0, Math.nextDown(1.0)), sum = 0;
		for (var output : event.remnants()) {
			sum += output.mass() / total;
			if (fraction < sum) return output;
		}
		return event.remnants().getLast();
	}

	private static Vec3 offset(ImpactEvent event, BodyDefinition source, OrbitalBody target) {
		double total = event.remnants().stream().mapToDouble(OrbitalBody::mass).sum(), fraction = 0;
		for (var b : event.remnants()) {
			if (b.id().equals(target.id())) break;
			fraction += b.mass() / total;
		}
		double center = source.radius() * (2 * fraction + target.mass() / total - 1);
		int index = 0;
		for (int i = 0; i < event.sources().size(); i++) if (event.sources().get(i).id().equals(source.id())) index = i;
		double packed = 0;
		if (event.sources().size() == 2) {
			var a = event.sources().getFirst(); var b = event.sources().getLast();
			double distance = a.radius() + b.radius(), totalSource = a.mass() + b.mass();
			packed = index == 0 ? b.mass() / totalSource * distance : -a.mass() / totalSource * distance;
		}
		// A small accretion moves the primary crust by the small mass ratio, not by half a planet.
		// Integer translations keep source block entities one-to-one after voxel remeshing.
		return new Vec3(Math.rint(center), Math.rint(packed), 0);
	}

	record Source(OrbitalBody body, Vec3 offset) {}

	/** Blocks and structure membership must pick the same parent in overlapping material. */
	record Remesh(ImpactEvent event, OrbitalBody target, List<Source> sources) {
		Remesh(ImpactEvent event, OrbitalBody target) {
			this(event, target, event.sources().stream()
				.map(body -> new Source(body, offset(event, body.definition, target))).toList());
		}

		boolean outside(Vec3 p) {
			return dev.vanadium.cube.CubePlanetMath.roundedCubeDistance(p.x, p.y, p.z,
				target.radius(), target.definition.rounding()) > dev.vanadium.terrain.TerrainEnvelope.CRUST_MARGIN;
		}

		Source material(Vec3 local) {
			double nearest = Double.POSITIVE_INFINITY;
			Source selected = null;
			for (var source : sources) {
				Vec3 previous = local.add(source.offset);
				double radius = source.body.radius();
				if (Math.max(Math.abs(previous.x), Math.max(Math.abs(previous.y), Math.abs(previous.z))) > radius + 32
					|| !owner(event, source.body.definition, previous).id().equals(target.id())) continue;
				double distance = previous.lengthSqr() / (radius * radius);
				if (distance < nearest) { nearest = distance; selected = source; }
			}
			return selected;
		}
	}

	synchronized boolean createStructureStarts(String id, net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension,
			net.minecraft.world.level.chunk.ChunkAccess chunk) {
		var mesh = remeshes.get(id);
		if (mesh == null) return false;
		projectedStarts(mesh, world.server().getLevel(dimension), chunk.getPos()).forEach(chunk::setStartForStructure);
		return true;
	}

	synchronized boolean hasAncestors(String id) { return remeshes.containsKey(id); }

	/** A missing source start is reconstructed while the caller owns the lineage monitor. */
	public static final class OriginalStructureChunk extends ProtoChunk {
		OriginalStructureChunk(ChunkPos pos, ServerLevel level) {
			super(pos, UpgradeData.EMPTY, level, level.palettedContainerFactory(), null);
		}
	}

	/** Immutable procedural history for orbital estimates. Never read a region, allocate a bank or request a chunk. */
	public record SurfaceEstimate(BodyDefinition body, Remesh mesh, List<SurfaceEstimate> parents) {
		public BlockState block(Vec3 p) {
			if (mesh != null) {
				if (mesh.outside(p)) return Blocks.AIR.defaultBlockState();
				var source = mesh.material(p);
				if (source != null) return parents.get(mesh.sources.indexOf(source)).block(p.add(source.offset));
			}
			return BodyChunkGenerator.material(body, p);
		}

		/** Conservative bound for a cube of voxel centres. A partial overlap can select the parent or the fallback. */
		public boolean empty(Vec3 middle, double half) {
			double distance = dev.vanadium.cube.CubePlanetMath.roundedCubeDistance(middle.x, middle.y, middle.z,
				body.radius(), body.rounding()) - Math.sqrt(3) * half;
			if (mesh == null) return distance > 7; // maximum terrain relief is 5 * (1 + .35)
			if (distance > dev.vanadium.terrain.TerrainEnvelope.CRUST_MARGIN) return true;
			boolean covered = false;
			for (int i = 0; i < parents.size(); i++) {
				var source = mesh.sources.get(i);
				var p = middle.add(source.offset);
				double edge = Math.max(Math.abs(p.x), Math.max(Math.abs(p.y), Math.abs(p.z)));
				double limit = source.body.radius() + 32;
				if (edge - half > limit) continue;
				// A fragment cut is monotone along source X, so testing the endpoints bounds the whole interval.
				var first = owner(mesh.event, source.body.definition, p.add(-half, 0, 0));
				var last = owner(mesh.event, source.body.definition, p.add(half, 0, 0));
				if (first == last && first != mesh.target) continue;
				if (!parents.get(i).empty(p, half)) return false;
				if (first == mesh.target && last == mesh.target && edge + half <= limit) covered = true;
			}
			return covered || distance > 7;
		}
	}

	synchronized SurfaceEstimate surfaceEstimate(String id, Map<String, SurfaceEstimate> known) {
		var cached = known.get(id);
		if (cached != null) return cached;
		var mesh = remeshes.get(id);
		var parents = mesh == null ? List.<SurfaceEstimate>of() : mesh.sources.stream()
			.map(source -> surfaceEstimate(source.body.id(), known)).toList();
		var result = new SurfaceEstimate(world.definition(id), mesh, parents);
		known.put(id, result);
		return result;
	}

	private Map<Structure, StructureStart> projectedStarts(Remesh mesh, ServerLevel level, ChunkPos pos) {
		var parts = new ArrayList<InheritedStructures.Part>();
		var target = bindings(level);
		var column = target.generationColumn(level.dimension(), pos);
		if (column == null) return Map.of();
		for (var source : mesh.sources) if (source.body.definition.landable()) {
			var parent = bindings(world.ensureLevel(source.body.id()));
			var frame = column.frame().coordinates();
			var offset = source.offset();
			var shifted = new TerrainFrame(frame.face(), frame.anchor().offset((long) offset.x, (long) offset.y, (long) offset.z), frame.origin());
			var visited = new HashMap<ResourceKey<Level>, Set<ChunkPos>>();
			for (var slice : parent.visibleSources(shifted, column.blocks())) {
				var archive = archive(source.body.id(), slice.frame().container().dimension());
				structures.collect(mesh, source, parent, archive.level, target, level, cp -> {
					var saved = archive.structureData(cp);
					if (saved != null) upgradeStructures(archive.level, cp, saved);
					return saved;
				}, pos, slice, visited.computeIfAbsent(archive.level.dimension(), ignored -> new java.util.HashSet<>()), parts);
			}
		}
		return InheritedStructures.assemble(pos, parts);
	}

	private synchronized boolean upgradeStructures(ServerLevel level, ChunkPos pos, InheritedStructures.Saved saved) {
		if (!(level.getChunkSource().getGenerator() instanceof BodyChunkGenerator body)) return false;
		var mesh = remeshes.get(body.definition.id());
		return mesh != null && structures.upgrade(body.definition.id(), level, pos, saved, anchor -> projectedStarts(mesh, level, anchor));
	}

	public boolean upgradeStructures(ServerLevel level, ChunkPos pos, ChunkStatus status, CompoundTag data) {
		return status.isOrAfter(ChunkStatus.STRUCTURE_STARTS) && upgradeStructures(level, pos,
			new InheritedStructures.Saved(data, status.isOrAfter(ChunkStatus.STRUCTURE_REFERENCES)));
	}

	public synchronized void stampStructures(BodyChunkGenerator body, ChunkStatus status, CompoundTag data) {
		if (status.isOrAfter(ChunkStatus.STRUCTURE_STARTS) && remeshes.containsKey(body.definition.id()))
			InheritedStructures.stamp(data, world.server().getWorldGenSettings().options().generateStructures());
	}

	private Archive archive(String id, ResourceKey<Level> dimension) {
		return archives.computeIfAbsent(dimension, key -> new Archive(id, world.server().getLevel(key), retirementClocks.get(id)));
	}

	/** Remeshing writes raw blocks into protochunks, bypassing WorldGenRegion's POI updates. */
	void restorePointsOfInterest(ServerLevel level, LevelChunk chunk, BodyChunkGenerator generator) {
		synchronized (this) {
			if (!remeshes.containsKey(generator.definition.id()) || deaths.containsKey(generator.definition.id())) return;
		}
		var resolver = bindings(level);
		var points = level.getPoiManager();
		// Read the chunk itself: its FULL-load callback cannot wait on another load of this chunk.
		// Existing records carry occupancy and must not be replaced on every reopen.
		chunk.findBlocks(PoiTypes::hasPoi, (pos, state) -> {
			var source = resolver.frameAt(GlobalPos.of(level.dimension(), pos));
			if (source == null) return;
			var recorded = points.getType(pos);
			var expected = PoiTypes.forState(state).filter(type -> resolver.owner(source.coordinates().local(pos)) == source);
			if (recorded.equals(expected)) return;
			if (recorded.isPresent()) points.remove(pos);
			expected.ifPresent(type -> points.add(pos.immutable(), type));
		});
	}

	public synchronized Location forward(String id, Vec3 local) {
		return forward(id, local, Long.MAX_VALUE);
	}

	/** Original material at a surviving cell. Procedural material has no earlier address. */
	synchronized Location origin(String id, Vec3 local) {
		for (int depth = 0; remeshes.containsKey(id); depth++) {
			if (depth >= 4096) throw new IllegalStateException("Terrain lineage cycle");
			var mesh = remeshes.get(id);
			if (mesh.outside(local)) break;
			var parent = mesh.material(local);
			if (parent == null || !parent.body.definition.landable()) break;
			local = local.add(parent.offset);
			id = parent.body.id();
		}
		return new Location(id, local);
	}

	private Location forward(String id, Vec3 local, long through) {
		for (int depth = 0; deaths.containsKey(id); depth++) {
			var event = deaths.get(id);
			if (event.sequence() > through) break;
			if (depth >= 4096) throw new IllegalStateException("Terrain lineage cycle");
			String sourceId = id;
			var source = event.sources().stream().filter(b -> b.id().equals(sourceId)).findFirst().orElseThrow();
			var target = owner(event, source.definition, local);
			local = local.subtract(offset(event, source.definition, target));
			id = target.id();
		}
		return new Location(id, local);
	}

	/** Resolve the referenced cell using its own frame and fracture owner, without loading either chunk. */
	public synchronized GlobalPos resolve(GlobalPos link) {
		return resolve(link, Long.MAX_VALUE, null);
	}

	synchronized TerrainResolver bindings(ServerLevel level) {
		var published = dev.vanadium.terrain.TerrainStorage.of(level.getServer()).bindings(level.dimension());
		if (published != null) return published;
		return bindings.computeIfAbsent(level, container -> {
			var layout = SeamLayout.of(container);
			return TerrainResolver.legacy((layout.nether ? "nether/" : "body/") + layout.body.id(), container, layout);
		});
	}

	private GlobalPos resolve(GlobalPos link, long through, Set<Location> unbound) {
		var level = world.server().getLevel(link.dimension());
		if (level == null) return link;
		var original = dev.vanadium.terrain.TerrainStorage.terrainLevel(level);
		var layout = SeamLayout.of(original);
		if (layout == null || layout.nether || !SolarWorld.dimension(layout.body.id()).equals(original.dimension())
			|| !deaths.containsKey(layout.body.id())) return link;
		var source = bindings(level).decode(link);
		if (source == null) return link;
		var cell = source.cell();
		var next = forward(layout.body.id(), new Vec3(cell.x(), cell.y(), cell.z()), through);
		if (next.body().equals(layout.body.id()) || !world.definition(next.body()).landable()) return link;
		// Fracture translations are integral. Keep an out-of-binding reference in its original frame.
		var p = next.local();
		var address = new TerrainAddress("body/" + next.body(), new TerrainAddress.Cell((long) p.x, (long) p.y, (long) p.z));
		var target = bindings(world.ensureLevel(next.body()));
		var resolved = target.resolve(address);
		if (resolved != null) return resolved;
		if (target.generation() != null) {
			if (unbound != null) unbound.add(next);
			else if (world.server().isSameThread()) return world.terrainAt(next.body(), address.cell()).storage(address.cell());
		}
		return link;
	}

	public synchronized Sample sample(String id, Vec3 local) { return sample(id, local, 0, null, id, local); }

	/** A packed delay does not run while its chunk is unloaded. Only rewind a save made after the freeze. */
	static int frozenDelay(int delay, long savedAt, long frozenAt) {
		if (savedAt <= frozenAt) return Math.max(0, delay);
		long rewind = savedAt - frozenAt;
		if (rewind < 0 || rewind >= (long) Integer.MAX_VALUE - delay) return Integer.MAX_VALUE;
		return (int) Math.max(0L, delay + rewind);
	}

	/** Resolve original-generation dependencies before a remnant worker writes any voxels. */
	public CompletableFuture<Void> prepare(String id, SeamLayout layout, ChunkPos pos) {
		var level = world.ensureLevel(id);
		if (!(level.getChunkSource().getGenerator() instanceof BodyChunkGenerator generator) || generator.layout() != layout)
			throw new IllegalArgumentException("Not the original terrain generator for " + id);
		return prepare(generator, pos, level.getMinY(), level.getMaxY());
	}

	CompletableFuture<Void> prepare(BodyChunkGenerator generator, ChunkPos chunk, int minY, int maxY) {
		var needed = new Dependencies();
		synchronized (this) {
			String id = generator.definition.id();
			if (!births.containsKey(id)) return CompletableFuture.completedFuture(null);
			generator.visit(chunk, minY, maxY, (pos, p, frame) ->
				sample(id, new Vec3(p.x(), p.y(), p.z()), 0, needed, id, Vec3.ZERO));
		}
		if (!needed.chunks.isEmpty()) {
			// Original generation may introduce a typed endpoint we could not see before its snapshot was complete.
			return CompletableFuture.allOf(needed.chunks.stream().map(source -> source.archive.prepare(source.pos))
				.toArray(CompletableFuture[]::new)).thenComposeAsync(ignored -> prepare(generator, chunk, minY, maxY));
		}
		if (needed.placements.isEmpty()) return CompletableFuture.completedFuture(null);
		var level = world.server().getLevel(generator.dimension());
		var executor = ((ChunkMapAccessor) level.getChunkSource().chunkMap).vanadium$mainThreadExecutor();
		return CompletableFuture.runAsync(() -> {
			for (var target : needed.placements) world.terrainAt(target.body(), cell(target.local()));
		}, executor::schedule);
	}

	/** A synchronous target getChunk must also service its source dimension's generation queue. */
	public boolean pollTasks() {
		if (POLLING.get()) return false;
		List<Archive> active;
		synchronized (this) { active = archives.values().stream().filter(Archive::preparing).toList(); }
		POLLING.set(true);
		try {
			for (var archive : active) if (archive.level.getChunkSource().pollTask()) return true;
			return false;
		} finally { POLLING.remove(); }
	}

	private Sample sample(String id, Vec3 local, int depth, Dependencies needed, String output, Vec3 outputLocal) {
		if (depth > 4096) throw new IllegalStateException("Terrain lineage cycle");
		var definition = world.definition(id);
		if (depth > 0 && definition.landable()) {
			var original = world.ensureLevel(id);
			var cell = cell(local);
			var owner = bindings(original).owner(cell);
			if (owner != null) {
				var archive = archive(id, owner.container().dimension());
				var pos = owner.coordinates().storage(cell);
				Sample saved = archive.sample(pos);
				if (saved != null) {
					if (saved.data() == null) return saved;
					if (needed != null) {
						var dimension = owner.container().dimension();
						TerrainBlockReferences.inherit(saved.data(), dimension, dimension,
							link -> resolve(link, births.get(output).sequence(), needed.placements));
						return saved;
					}
					var target = bindings(world.ensureLevel(output)).owner(cell(outputLocal));
					if (target == null) return saved;
					var offset = local.subtract(outputLocal);
					var coordinates = target.coordinates();
					var shifted = new TerrainFrame(coordinates.face(), coordinates.anchor().offset((long) offset.x,
						(long) offset.y, (long) offset.z), coordinates.origin());
					var data = TerrainBlockReferences.inherit(saved.data(), owner.container().dimension(), target.container().dimension(),
						link -> resolve(link, births.get(output).sequence(), null));
					data = TerrainBlockGeometry.remap(data, owner.coordinates(), shifted);
					return new Sample(saved.state(), data, saved.blocks(), saved.fluids());
				}
				if (!births.containsKey(id) && !(original.getChunkSource().getGenerator() instanceof BodyChunkGenerator)
					&& needed != null) {
					needed.chunks.add(new SourceChunk(archive, ChunkPos.containing(pos)));
					return air();
				}
			} else if (!(original.getChunkSource().getGenerator() instanceof BodyChunkGenerator)) {
				return air();
			}
		}
		var mesh = remeshes.get(id);
		if (mesh == null) return new Sample(BodyChunkGenerator.material(definition, local), null);
		if (mesh.outside(local)) return air();
		var material = mesh.material(local);
		// A surviving excavation is air too. Filling it from an overlapping source would erase rooms.
		if (material != null) {
			var materialSource = material.body;
			var materialPoint = local.add(material.offset);
			var sample = sample(materialSource.id(), materialPoint, depth + 1, needed, output, outputLocal);
			if (definition.landable()) {
				int from = SeamLayout.dominantFace(materialPoint.x, materialPoint.y, materialPoint.z);
				int to = SeamLayout.dominantFace(local.x, local.y, local.z);
				var targetLayout = SeamLayout.of(world.ensureLevel(id));
				return new Sample(dev.vanadium.seam.SeamStates.remesh(targetLayout, sample.state(), from, to),
					sample.data(), sample.blocks(), sample.fluids());
			}
			return sample;
		}
		return new Sample(BodyChunkGenerator.material(definition, local), null);
	}

	static Cell cell(Vec3 local) {
		return new Cell((long) Math.floor(local.x + 0.5), (long) Math.floor(local.y + 0.5), (long) Math.floor(local.z + 0.5));
	}

	/** Existing chunks are flushed and frozen; missing original chunks complete through an asynchronous dependency. */
	private static final class Archive implements AutoCloseable {
		private final ServerLevel level;
		private final String body;
		private final RegionFileStorage regions;
		private final RegionFileStorage generated;
		private final Long retiredAt;
		private final Executor sourceThread;
		private final Map<Long, CompletableFuture<Void>> generating = new HashMap<>();
		private record Snapshot(SerializableChunkData data, long clock) {}
		private final Map<Long, Snapshot> chunks = new LinkedHashMap<>(64, 0.75F, true) {
			@Override protected boolean removeEldestEntry(Map.Entry<Long, Snapshot> entry) { return size() > 64; }
		};

		Archive(String body, ServerLevel level, Long retiredAt) {
			this.body = body;
			this.level = level;
			this.retiredAt = retiredAt;
			// Synchronous destination chunk waits service this queue, but not the server's general task queue.
			sourceThread = ((ChunkMapAccessor) level.getChunkSource().chunkMap).vanadium$mainThreadExecutor()::schedule;
			var root = level.getServer().getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT);
			regions = new RegionFileStorage(new RegionStorageInfo(level.getServer().getWorldData().getLevelName(), level.dimension(), "chunk"),
				archivePath(root, "terrain-retired", body, level.dimension()), false);
			generated = new RegionFileStorage(new RegionStorageInfo(level.getServer().getWorldData().getLevelName(), level.dimension(), "inherited"),
				archivePath(root, "terrain-generated", body, level.dimension()).resolve("region"), false);
		}

		private Snapshot snapshot(ChunkPos pos) {
			if (chunks.containsKey(pos.pack())) return chunks.get(pos.pack());
			try {
				CompoundTag tag = generated.read(pos);
				boolean late = tag != null;
				if (tag == null) tag = regions.read(pos);
				var data = tag == null ? null : SerializableChunkData.parse(level, level.palettedContainerFactory(), tag);
				// Structure starts are authoritative early. An empty biome/starts-only protochunk has no voxel image yet.
				var required = level.getChunkSource().getGenerator() instanceof BodyChunkGenerator ? ChunkStatus.TERRAIN : ChunkStatus.FULL;
				if (data != null && data.chunkStatus().isBefore(required)) data = null;
				var snapshot = data == null ? null : new Snapshot(data, late || retiredAt == null ? data.lastUpdateTime() : retiredAt);
				chunks.put(pos.pack(), snapshot);
				return snapshot;
			} catch (IOException error) { throw new UncheckedIOException(error); }
		}

		/** Starts become authoritative before terrain exists. Do not require FULL or unpack block palettes here. */
		synchronized InheritedStructures.Saved structureData(ChunkPos pos) {
			try {
				var saved = InheritedStructures.readSaved(regions, pos);
				return saved != null ? saved : InheritedStructures.readSaved(generated, pos);
			} catch (IOException error) { throw new UncheckedIOException(error); }
		}

		synchronized Sample sample(BlockPos pos) {
			if (pos.getY() < level.getMinY() || pos.getY() > level.getMaxY()) return air();
			Snapshot snapshot = snapshot(ChunkPos.containing(pos));
			if (snapshot == null) return null;
			var data = snapshot.data();
			for (var section : data.sectionData()) if (section.y() == Math.floorDiv(pos.getY(), 16) && section.chunkSection() != null) {
				BlockState state = section.chunkSection().getBlockState(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15);
				CompoundTag blockEntity = null;
				if (state.hasBlockEntity()) for (var tag : data.blockEntities())
					if (tag.getIntOr("x", 0) == pos.getX() && tag.getIntOr("y", 0) == pos.getY() && tag.getIntOr("z", 0) == pos.getZ()) { blockEntity = tag; break; }
				return new Sample(state, blockEntity, pending(data.packedTicks().blocks(), pos, snapshot),
					pending(data.packedTicks().fluids(), pos, snapshot));
			}
			return air();
		}

		synchronized boolean preparing() { return !generating.isEmpty(); }

		synchronized CompletableFuture<Void> prepare(ChunkPos pos) {
			var current = generating.get(pos.pack());
			if (current != null) return current;
			// Another remnant may have finished the very same source since we collected dependencies.
			if (snapshot(pos) != null) return CompletableFuture.completedFuture(null);
			var source = level.getChunkSource();
			var ready = CompletableFuture.supplyAsync(() -> source.addTicketAndLoadWithRadius(VanadiumMod.INHERITANCE_TICKET, pos, 0), sourceThread)
				.thenCompose(load -> load)
				.thenRunAsync(() -> freezeGenerated(pos), sourceThread)
				.whenCompleteAsync((unused, error) -> {
					try { source.removeTicketWithRadius(VanadiumMod.INHERITANCE_TICKET, pos, 0); }
					finally { synchronized (this) { generating.remove(pos.pack()); } }
				}, sourceThread);
			generating.put(pos.pack(), ready);
			return ready;
		}

		private void freezeGenerated(ChunkPos pos) {
			var chunk = level.getChunkSource().getChunkNow(pos.x(), pos.z());
			if (chunk == null) throw new IllegalStateException("Original terrain unavailable: " + level.dimension() + " " + pos);
			var data = SerializableChunkData.copyOf(level, chunk);
			synchronized (this) {
				try {
					generated.write(pos, data.write());
					generated.flush();
				} catch (IOException error) { throw new UncheckedIOException(error); }
				chunks.put(pos.pack(), new Snapshot(data, data.lastUpdateTime()));
			}
		}

		private <T> List<Pending<T>> pending(List<SavedTick<T>> ticks, BlockPos pos, Snapshot snapshot) {
			if (ticks.isEmpty()) return List.of();
			var result = new ArrayList<Pending<T>>();
			for (int i = 0; i < ticks.size(); i++) {
				var tick = ticks.get(i);
				if (!tick.pos().equals(pos)) continue;
				int delay = frozenDelay(tick.delay(), snapshot.data().lastUpdateTime(), snapshot.clock());
				result.add(new Pending<>(TerrainTickOrder.relocate(tick, pos, delay),
					level.dimension() == SolarWorld.dimension(body) ? body : level.dimension().identifier().toString(), ChunkPos.pack(pos), i));
			}
			return List.copyOf(result);
		}

		@Override public synchronized void close() throws IOException {
			try { regions.close(); } finally { generated.close(); }
		}
	}

	public static BlockPos storage(SeamLayout layout, Vec3 local) {
		return BlockPos.containing(storagePosition(layout, local));
	}

	/**
	 * The canonical storage position owns a shared cube cell. Seam folds let one voxel be addressed by two face
	 * strips; scheduled ticks and inherited block entities belong only to the owner, never to a second ticking copy.
	 */
	public static boolean owns(SeamLayout layout, BlockPos pos) {
		return storage(layout, CelestialWorld.local(layout, Vec3.atCenterOf(pos))).equals(pos);
	}

	public static Vec3 storagePosition(SeamLayout layout, Vec3 local) {
		int face = SeamLayout.dominantFace(local.x, local.y, local.z);
		int[] m = layout.rotation(face);
		return new Vec3(m[0] * local.x + m[3] * local.y + m[6] * local.z + layout.offsetX(face) + 0.5,
			m[1] * local.x + m[4] * local.y + m[7] * local.z + layout.centerY + 0.5,
			m[2] * local.x + m[5] * local.y + m[8] * local.z + 0.5);
	}

	@Override public synchronized void close() {
		for (var archive : archives.values()) try { archive.close(); } catch (IOException e) { throw new UncheckedIOException(e); }
		archives.clear();
	}
}
