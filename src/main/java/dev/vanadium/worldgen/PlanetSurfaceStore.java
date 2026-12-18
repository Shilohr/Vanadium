package dev.vanadium.worldgen;

import dev.vanadium.cube.SeamLayout;
import dev.vanadium.network.CubeNetworking;
import dev.vanadium.space.BodyChunkGenerator;
import dev.vanadium.terrain.TerrainBlockAccess;
import dev.vanadium.terrain.TerrainResolver;
import dev.vanadium.terrain.TerrainStorage;
import dev.vanadium.worldgen.PlanetSurface.Key;
import dev.vanadium.worldgen.PlanetSurface.Sample;
import dev.vanadium.worldgen.PlanetSurface.Tile;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.phys.Vec3;
import org.slf4j.LoggerFactory;

/**
 * Server-thread chunk snapshots, worker-thread sampling and disk I/O. This never loads or generates a chunk.
 * The per-world cache is disposable; the authoritative chunks and world generation remain untouched.
 */
public final class PlanetSurfaceStore {
	private static final Map<ServerLevel, PlanetSurfaceStore> STORES = new IdentityHashMap<>();
	private static final int MAX_SNAPSHOTS = 8192, MAX_DIRTY = 4096;
	private static final OrbitalSamples.Refinement REFINEMENT = OrbitalSamples.findRefinement();
	private static final boolean FILTER_ROOFS = "auto".equals(System.getProperty("vanadium.orbitalRoofs", "auto"));
	private final ServerLevel level;
	private final SeamLayout layout;
	private final BodyChunkGenerator body;
	private final dev.vanadium.space.TerrainLineage.SurfaceEstimate surfaceEstimate;
	private final double radius;
	private final Path file;
	private final ExecutorService worker = Executors.newSingleThreadExecutor(task -> {
		Thread thread = new Thread(task, "Vanadium orbital surface");
		thread.setDaemon(true);
		return thread;
	});
	private final ExecutorService samplers = Executors.newFixedThreadPool(
		Math.min(4, Math.max(1, Runtime.getRuntime().availableProcessors() / 2)), task -> {
			Thread thread = new Thread(task, "Vanadium orbital sampler");
			thread.setDaemon(true);
			thread.setPriority(Thread.NORM_PRIORITY - 1);
			return thread;
		});
	// Accessed only on the worker.
	// Samplers read this immutable snapshot between applyCaptures calls; insertion order keeps reads non-mutating.
	record ColumnId(ResourceKey<Level> dimension, long chunk) {}
	private final LinkedHashMap<ColumnId, Sample[]> snapshots = new LinkedHashMap<>();
	private final Map<ColumnId, GeneratedSurface.Roof> roofs = new HashMap<>();
	private final ThreadLocal<LinkedHashMap<Long, Sample>> estimates =
		ThreadLocal.withInitial(() -> new LinkedHashMap<>(1024, 0.75F, true));
	private final LinkedHashMap<Key, Entry> tiles = new LinkedHashMap<>(256, 0.75F, true);
	private final OrbitalSamples samples = new OrbitalSamples(REFINEMENT);
	private final ThreadLocal<BiomeResolver> biomes;
	private final ConcurrentHashMap<ColumnId, Sample[]> captured = new ConcurrentHashMap<>();
	// Accessed only on the server thread.
	private final LinkedHashSet<ColumnId> dirty = new LinkedHashSet<>();
	private final ConcurrentHashMap<ColumnId, java.lang.ref.WeakReference<LevelChunk>> dirtyChunks = new ConcurrentHashMap<>();
	private final Map<UUID, LinkedHashSet<Integer>> requests = new LinkedHashMap<>();
	private CompletableFuture<byte[]> base;
	private volatile boolean busy, closed;
	private boolean changed;
	private long lastSave;
	private float maximumExact;
	private record Entry(Tile tile, Set<ColumnId> chunks) {}

	private PlanetSurfaceStore(ServerLevel level) {
		this.level = level;
		layout = Objects.requireNonNull(SeamLayout.of(level));
		var resolver = TerrainBlockAccess.bindings(level);
		body = level.getChunkSource().getGenerator() instanceof BodyChunkGenerator generator
			&& resolver != null && resolver.generation() != null ? generator : null;
		radius = body == null ? layout.radius : body.definition.radius();
		surfaceEstimate = body == null ? null : body.surfaceEstimate();
		maximumExact = layout.radius;
		file = ((dev.vanadium.mixin.space.MinecraftServerAccessor) level.getServer()).vanadium$storage()
			.getDimensionPath(level.dimension()).resolve(body == null ? "data/vanadium-orbital-v1.dat" : "data/vanadium-orbital-v2.dat");
		biomes = ThreadLocal.withInitial(() -> level.getChunkSource().getGenerator().getBiomeSource().createResolver(
			level.getChunkSource().randomState().createClimateSampler(SamplerContext.builder().enableCaches().build())));
		worker.execute(this::readCache);
	}

	public static synchronized PlanetSurfaceStore of(ServerLevel level) {
		return STORES.computeIfAbsent(TerrainStorage.terrainLevel(level), PlanetSurfaceStore::new);
	}

	public static synchronized void clear() {
		for (PlanetSurfaceStore store : STORES.values()) {
			store.closed = true;
			store.flushLoaded();
			var finished = store.worker.submit(() -> { store.samples.clear(); store.applyCaptures(); store.writeCache(); });
			store.worker.shutdown();
			try { finished.get(30, TimeUnit.SECONDS); }
			catch (Exception e) { LoggerFactory.getLogger("vanadium").warn("Orbital cache did not finish saving", e); }
			store.samplers.shutdown();
		}
		STORES.clear();
	}

	public CompletableFuture<byte[]> base() {
		if (base == null) base = CompletableFuture.supplyAsync(() -> {
			applyCaptures();
			byte[] bytes = new byte[6 * PlanetSurface.TILE_BYTES];
			for (int face = 0; face < 6; face++) {
				byte[] tile = tile(new Key(face, 0, 0, 0)).encode();
				System.arraycopy(tile, 0, bytes, face * PlanetSurface.TILE_BYTES, tile.length);
			}
			return bytes;
		}, worker);
		return base;
	}

	public static void request(ServerPlayer player, String body, int[] ids) {
		var server = player.level().getServer();
		var world = dev.vanadium.space.SolarWorld.of(server);
		ServerLevel level;
		if (world == null) {
			if (!body.equals("home")) return;
			level = server.overworld();
		} else {
			var state = world.simulation().body(body);
			if (state == null || !state.definition.landable()) return;
			level = world.ensureLevel(body);
		}
		if (SeamLayout.of(level) == null || ids.length > 32) return;
		var store = of(level);
		var queue = store.requests.computeIfAbsent(player.getUUID(), key -> new LinkedHashSet<>());
		// The client supplies its current priority window, replacing work for views it has already left.
		queue.clear();
		for (int id : ids) {
			try {
				Key key = Key.of(id);
				if (key.level() <= PlanetSurface.maxLevel(store.radius)) queue.add(id);
			} catch (IllegalArgumentException ignored) {}
		}
	}

	public static void dirty(ServerLevel level, ChunkPos pos) {
		dirty(level, pos, false);
	}

	public static void loaded(ServerLevel level, LevelChunk chunk) {
		remember(level, chunk, false);
	}

	public static void changed(ServerLevel level, LevelChunk chunk) {
		remember(level, chunk, true);
	}

	private static void remember(ServerLevel level, LevelChunk chunk, boolean urgent) {
		if (!eligible(level)) return;
		var store = of(level);
		if (!store.accepts(level, chunk.getPos())) return;
		// getChunkNow excludes some fully generated, non-ticking chunks. Keep a weak reference to the actual event chunk.
		if (level.getServer().isSameThread() && store.dirtyChunks.size() < MAX_DIRTY)
			store.dirtyChunks.put(new ColumnId(level.dimension(), chunk.getPos().pack()), new java.lang.ref.WeakReference<>(chunk));
		dirty(level, chunk.getPos(), urgent);
	}

	private static void dirty(ServerLevel level, ChunkPos pos, boolean urgent) {
		if (!eligible(level)) return;
		var store = of(level);
		synchronized (store.dirty) {
			if (!store.accepts(level, pos)) return;
			var id = new ColumnId(level.dimension(), pos.pack());
			if (urgent) {
				store.dirty.addFirst(id);
				if (store.dirty.size() > MAX_DIRTY) store.dirtyChunks.remove(store.dirty.removeLast());
			} else if (store.dirty.size() < MAX_DIRTY) store.dirty.add(id);
		}
	}

	public static void unloading(ServerLevel level, LevelChunk chunk) {
		PlanetSurfaceStore store;
		synchronized (PlanetSurfaceStore.class) { store = STORES.get(TerrainStorage.terrainLevel(level)); }
		if (store == null || store.closed) return;
		var id = new ColumnId(level.dimension(), chunk.getPos().pack());
		boolean changed;
		synchronized (store.dirty) { changed = store.dirty.remove(id); }
		store.dirtyChunks.remove(id);
		if (changed && store.captured.size() < MAX_DIRTY) store.captured.put(id, store.snapshot(chunk));
	}

	private static boolean eligible(ServerLevel level) {
		var layout = SeamLayout.of(TerrainStorage.terrainLevel(level));
		return layout != null && !layout.nether && !dev.vanadium.space.SolarWorld.retired(level)
			&& (level.dimension() == Level.OVERWORLD || dev.vanadium.space.SolarWorld.of(level.getServer()) != null);
	}

	private boolean accepts(ServerLevel source, ChunkPos pos) {
		if (source == level) return body == null ? !layout.emptyChunk(pos) : layout.inRegion(pos.getMiddleBlockX(), pos.getMiddleBlockZ());
		if (body == null) return false;
		var resolver = TerrainStorage.of(level.getServer()).bindings(source.dimension());
		var chart = resolver.pageFrameAt(source.dimension(), pos.getMiddleBlockX(), pos.getMiddleBlockZ());
		if (chart == null) return false;
		var origin = chart.coordinates().origin();
		var grid = TerrainStorage.of(level.getServer()).manifest(resolver.legacy().layout().terrain()).grid();
		int x = pos.getMiddleBlockX() - origin.getX(), z = pos.getMiddleBlockZ() - origin.getZ();
		return x >= 0 && x < grid.width() && z >= 0 && z < grid.width();
	}

	private void flushLoaded() {
		List<ColumnId> remaining;
		synchronized (dirty) { remaining = List.copyOf(dirty); dirty.clear(); }
		for (var id : remaining) {
			LevelChunk chunk = dirtyChunk(id);
			if (chunk != null) captured.put(id, snapshot(chunk));
		}
	}

	private LevelChunk dirtyChunk(ColumnId id) {
		var reference = dirtyChunks.remove(id);
		var source = level.getServer().getLevel(id.dimension);
		LevelChunk chunk = source == null ? null : source.getChunkSource().getChunkNow(ChunkPos.getX(id.chunk), ChunkPos.getZ(id.chunk));
		return chunk != null ? chunk : reference == null ? null : reference.get();
	}

	public static void tick(ServerLevel level) {
		PlanetSurfaceStore store;
		synchronized (PlanetSurfaceStore.class) { store = STORES.get(level); }
		if (store == null || store.closed) return;
		store.tick();
	}

	private void tick() {
		// At most four immutable snapshots or 1.5 ms per tick; never load a chunk to obtain one.
		long snapshotStart = System.nanoTime();
		for (int i = 0; i < 4; i++) {
			ColumnId id = null;
			synchronized (dirty) {
				if (!dirty.isEmpty() && captured.size() < MAX_DIRTY) {
					id = dirty.iterator().next();
					dirty.remove(id);
				}
			}
			if (id == null) break;
			LevelChunk chunk = dirtyChunk(id);
			if (chunk != null) captured.put(id, snapshot(chunk));
			if (System.nanoTime() - snapshotStart >= 1_500_000) break;
		}
		if (busy) return;
		List<ServerPlayer> players = level.getServer().getPlayerList().getPlayers();
		requests.keySet().removeIf(id -> players.stream().noneMatch(p -> p.getUUID().equals(id)));
		// Round-robin by moving the serviced player to the end. Short turns keep edits responsive.
		for (UUID id : List.copyOf(requests.keySet())) {
			var queue = requests.get(id);
			if (queue.isEmpty()) continue;
			int[] batch = queue.stream().limit(2).mapToInt(Integer::intValue).toArray();
			for (int key : batch) queue.remove(key);
			requests.remove(id);
			requests.put(id, queue);
			busy = true;
			worker.execute(() -> {
				try {
					applyCaptures();
					for (int key : batch) {
						if (closed) break;
						Tile tile = tile(Key.of(key));
						level.getServer().execute(() -> {
							ServerPlayer player = level.getServer().getPlayerList().getPlayer(id);
							if (!closed && player != null) ServerPlayNetworking.send(player,
								new CubeNetworking.SurfaceTilePayload(layout.body.id(), key, tile.encode()));
						});
					}
					savePeriodically();
				} catch (Exception e) {
					if (!closed) LoggerFactory.getLogger("vanadium").error("Orbital surface sampling failed", e);
				} finally { busy = false; }
			});
			return;
		}
		if (!captured.isEmpty()) {
			busy = true;
			worker.execute(() -> {
				try { applyCaptures(); savePeriodically(); } finally { busy = false; }
			});
		}
	}

	private Sample[] snapshot(LevelChunk chunk) {
		Sample[] data = new Sample[256];
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		var source = (ServerLevel) chunk.getLevel();
		var resolver = TerrainBlockAccess.bindings(source);
		var frame = body == null ? null : resolver.frameAt(GlobalPos.of(source.dimension(), chunk.getPos().getMiddleBlockPosition(0)));
		for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
			int sx = chunk.getPos().getMinBlockX() + x, sz = chunk.getPos().getMinBlockZ() + z;
			int y = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);
			int minY = source.getMinY();
			if (frame != null) {
				var coords = frame.coordinates();
				var column = coords.face().fromLocal(coords.local(pos.set(sx, y, sz)));
				var bands = resolver.skyBands(coords.face(), column.x(), column.z());
				int highest = minY - 1;
				for (var band : bands.reversed()) if (band.frame() == frame && y >= band.minY()) {
					highest = Math.min(y, band.maxY());
					minY = band.minY();
					break;
				}
				y = highest;
				if (y < minY) {
					data[z * 16 + x] = GeneratedSurface.EMPTY;
					continue;
				}
			}
			pos.set(sx, y, sz);
			var state = chunk.getBlockState(pos);
			// Invisible markers, grasses and particles should not color an entire orbital patch.
			for (int i = 0; (i < 32 || frame != null) && y > minY && state.getMapColor(source, pos) == MapColor.NONE; i++) {
				pos.setY(--y);
				state = chunk.getBlockState(pos);
			}
			if (frame != null && state.getMapColor(source, pos) == MapColor.NONE) {
				data[z * 16 + x] = GeneratedSurface.EMPTY;
				continue;
			}
			var biome = chunk.getNoiseBiome(sx >> 2, y >> 2, sz >> 2).value();
			boolean water = state.is(Blocks.WATER);
			int color = state.getMapColor(source, pos).col;
			if (water) color = PlanetMap.scale(biome.getWaterColor(), Math.clamp(
				1 - (y - chunk.getHeight(Heightmap.Types.OCEAN_FLOOR, x, z)) / 60.0F, 0.35F, 1));
			else if (state.is(Blocks.SPRUCE_LEAVES)) color = 0x619961;
			else if (state.is(Blocks.BIRCH_LEAVES)) color = 0x80A755;
			else if (state.is(Blocks.OAK_LEAVES) || state.is(Blocks.JUNGLE_LEAVES) || state.is(Blocks.ACACIA_LEAVES)
				|| state.is(Blocks.DARK_OAK_LEAVES) || state.is(Blocks.MANGROVE_LEAVES)) color = biome.getFoliageColor();
			else if (state.is(Blocks.GRASS_BLOCK)) color = biome.getGrassColor(sx, sz);
			float height = y + 0.5F - (frame == null ? layout.centerY : frame.coordinates().origin().getY());
			data[z * 16 + x] = new Sample(height, color & 0xffffff,
				PlanetSurface.EXACT | (water ? PlanetSurface.WATER : 0) | (biome.getBaseTemperature() <= 0.15F ? PlanetSurface.COLD : 0));
		}
		return data;
	}

	private void applyCaptures() {
		Set<ColumnId> updates = new HashSet<>();
		Set<Integer> invalid = new HashSet<>();
		captured.forEach((id, data) -> {
			if (captured.remove(id, data)) {
				Sample[] old = snapshots.put(id, data);
				if (!Arrays.equals(old, data)) {
					indexSurface(id, data);
					updates.add(id);
					affected(id, data, old, invalid);
				}
			}
		});
		while (snapshots.size() > MAX_SNAPSHOTS) roofs.remove(snapshots.pollFirstEntry().getKey());
		if (updates.isEmpty()) return;
		// Even an unrelated edit may change maximumExact, roof traversal order or snapshot residency.
		samples.clear();
		changed = true;
		tiles.entrySet().removeIf(entry -> {
			if (!invalid.contains(entry.getKey().id()) && Collections.disjoint(entry.getValue().chunks, updates)) return false;
			invalid.add(entry.getKey().id());
			return true;
		});
		if (!closed && !invalid.isEmpty()) level.getServer().execute(() -> {
			if (closed) return;
			base = null;
			List<Integer> keys = invalid.stream().sorted().toList();
			for (int i = 0; i < keys.size(); i += 32) {
				int[] ids = keys.subList(i, Math.min(i + 32, keys.size())).stream().mapToInt(Integer::intValue).toArray();
				for (ServerPlayer player : level.getServer().getPlayerList().getPlayers())
					ServerPlayNetworking.send(player, new CubeNetworking.SurfaceInvalidPayload(layout.body.id(), ids));
			}
		});
	}

	/** Invalidate projected regions even if this server evicted a tile that a client still retains. */
	private void affected(ColumnId id, Sample[] data, Sample[] old, Set<Integer> invalid) {
		int sx = ChunkPos.getX(id.chunk) * 16, sz = ChunkPos.getZ(id.chunk) * 16;
		var owner = body == null ? null : chart(id);
		int storage = owner == null ? layout.faceIndexAt(sx) : owner.coordinates().face().ordinal();
		int[] m = layout.rotation(storage);
		long u0 = sx - layout.offsetX(storage), v0 = sz;
		if (owner != null) {
			var f = owner.coordinates();
			var column = f.face().fromLocal(f.local(new BlockPos(sx, 0, sz)));
			u0 = column.x(); v0 = column.z();
		}
		double[][] bounds = new double[6][4];
		for (double[] b : bounds) { b[0] = b[1] = Double.POSITIVE_INFINITY; b[2] = b[3] = Double.NEGATIVE_INFINITY; }
		for (Sample[] samples : old == null ? new Sample[][] {data} : new Sample[][] {data, old}) {
			for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
				var sample = samples[z * 16 + x];
				double u = u0 + x, v = v0 + z, h = owner == null ? sample.height() : GeneratedSurface.height(owner.coordinates(), sample);
				if (h <= 0) continue;
				Vec3 p = new Vec3(m[0] * u + m[1] * h + m[2] * v, m[3] * u + m[4] * h + m[5] * v,
					m[6] * u + m[7] * h + m[8] * v);
				double dominant = PlanetSurface.dominant(p);
				for (int face = 0; face < 6; face++) {
					double axis = face < 2 ? p.x : face < 4 ? p.y : p.z;
					if ((axis < 0) != ((face & 1) != 0) || dominant - Math.abs(axis) > 1) continue;
					double a = Math.clamp((PlanetSurface.u(p, face) + 1) * 0.5, 0, 1);
					double b = Math.clamp((PlanetSurface.v(p, face) + 1) * 0.5, 0, 1);
					double pad = 1 / dominant;
					bounds[face][0] = Math.min(bounds[face][0], a - pad); bounds[face][1] = Math.min(bounds[face][1], b - pad);
					bounds[face][2] = Math.max(bounds[face][2], a + pad); bounds[face][3] = Math.max(bounds[face][3], b + pad);
				}
			}
		}
		for (int face = 0; face < 6; face++) {
			double[] b = bounds[face];
			if (!Double.isFinite(b[0])) continue;
			for (int level = 0; level <= PlanetSurface.maxLevel(radius); level++) {
				int count = 1 << level;
				int x0 = Math.clamp((int) Math.floor(b[0] * count - 1e-5), 0, count - 1);
				int z0 = Math.clamp((int) Math.floor(b[1] * count - 1e-5), 0, count - 1);
				int x1 = Math.clamp((int) Math.floor(b[2] * count + 1e-5), 0, count - 1);
				int z1 = Math.clamp((int) Math.floor(b[3] * count + 1e-5), 0, count - 1);
				for (int z = z0; z <= z1; z++) for (int x = x0; x <= x1; x++) invalid.add(new Key(face, level, x, z).id());
			}
		}
	}

	private Tile tile(Key key) {
		Entry cached = tiles.get(key);
		if (cached != null) return cached.tile;
		float[] heights = new float[PlanetSurface.SAMPLES];
		int[] colors = new int[PlanetSurface.SAMPLES], flags = new int[PlanetSurface.SAMPLES];
		var revision = samples.enabled() ? bindings() : null;
		var nodes = samples.begin(key, revision);
		var candidates = FILTER_ROOFS ? GeneratedSurface.candidates(key, roofs.values()) : roofs.values();
		Set<ColumnId> chunks = ConcurrentHashMap.newKeySet();
		List<CompletableFuture<Void>> parts = new ArrayList<>();
		for (int start = 0; start <= PlanetSurface.CELLS; start += 5) {
			int first = start, end = Math.min(start + 5, PlanetSurface.NODES);
			parts.add(CompletableFuture.runAsync(() -> {
				Set<ColumnId> dependencies = new HashSet<>();
				Set<ColumnId> ray = nodes != null ? new HashSet<>() : dependencies;
				for (int z = first; z < end; z++) for (int x = 0; x <= PlanetSurface.CELLS; x++) {
					if (closed) throw new CancellationException("World closed");
					int n = z * PlanetSurface.NODES + x;
					// A bank can be bound while the samplers run. Keep the original per-ray resolver read.
					var resolver = bindings();
					var inherited = nodes != null && resolver == revision ? nodes[n] : null;
					Sample sample;
					if (inherited != null) {
						sample = inherited.sample();
						dependencies.addAll(inherited.columns());
					} else {
						if (nodes != null) ray.clear();
						sample = sample(key, x, z, ray, resolver, candidates);
						if (nodes != null) {
							dependencies.addAll(ray);
							nodes[n] = OrbitalSamples.Node.capture(sample, ray);
						}
					}
					heights[n] = sample.height(); colors[n] = sample.color(); flags[n] = sample.flags();
				}
				chunks.addAll(dependencies);
			}, samplers));
		}
		CompletableFuture.allOf(parts.toArray(CompletableFuture[]::new)).join();
		if (closed) throw new CancellationException("World closed");
		Tile tile = new Tile(key, heights, colors, flags);
		tiles.put(key, new Entry(tile, Set.copyOf(chunks)));
		if (nodes != null) samples.publish(key, nodes, bindings());
		trim(tiles, PlanetSurface.MAX_TILES);
		changed = true;
		return tile;
	}

	private TerrainResolver bindings() {
		return body == null ? null : TerrainStorage.of(level.getServer()).bindings(level.dimension());
	}

	private Sample sample(Key key, int x, int z, Set<ColumnId> chunks, TerrainResolver resolver,
			Collection<GeneratedSurface.Roof> candidates) {
		Vec3 d = PlanetSurface.direction(key.face(), key.u(x), key.v(z));
		if (body != null) {
			return GeneratedSurface.sample(surfaceEstimate, resolver, d, chunks, snapshots, candidates);
		}
		// A canonical face at a tie makes shared cube edges sample exactly the same storage column.
		int face = PlanetSurface.STORAGE_FACE[PlanetSurface.face(d)];
		Vec3 local = PlanetSurface.localDirection(layout, d);
		double t = layout.radius;
		Sample column = null;
		double[] recent = {t, t, t, t};
		for (int i = 0; i < 8; i++) {
			column = column(layout.offsetX(face) + (int) Math.floor(local.x * t + 0.5),
				(int) Math.floor(local.z * t + 0.5), chunks);
			double next = Math.max(1, column.height());
			recent[i % 4] = next;
			if (Math.abs(next - t) < 0.01) { t = next; break; }
			t = next;
			// Resolve a steep column's alternating fixed point by tracing its radial column crossings.
			if (i == 7) {
				double high = Arrays.stream(recent).max().orElse(t), low = Arrays.stream(recent).min().orElse(t);
				Sample hit = trace(local, face, high, low, chunks, true);
				if (hit == null) hit = trace(local, face, high, low, chunks, false);
				if (hit != null) { column = hit; t = hit.height(); }
			}
		}
		// Elevated roofs and canopies can enter a ray before its generator estimate. Trace cached columns from above.
		Sample exact = trace(local, face, maximumExact, t, chunks, true);
		if (exact != null) { column = exact; t = exact.height(); }
		return new Sample((float) (t - layout.radius), column.color(), column.flags());
	}

	private Sample trace(Vec3 d, int face, double high, double low, Set<ColumnId> dependencies, boolean exactOnly) {
		double ray = high;
		for (int i = 0; i < 768 && ray >= low; i++) {
			int x = (int) Math.floor(d.x * ray + 0.5), z = (int) Math.floor(d.z * ray + 0.5);
			double tx = Math.abs(d.x) < 1e-12 ? -Double.MAX_VALUE : (x - Math.signum(d.x) * 0.5) / d.x;
			double tz = Math.abs(d.z) < 1e-12 ? -Double.MAX_VALUE : (z - Math.signum(d.z) * 0.5) / d.z;
			double end = Math.max(low, Math.max(tx, tz));
			int sx = layout.offsetX(face) + x;
			var id = new ColumnId(level.dimension(), ChunkPos.pack(sx >> 4, z >> 4));
			dependencies.add(id);
			Sample[] data = snapshots.get(id);
			Sample sample = data != null ? data[(z & 15) * 16 + (sx & 15)] : exactOnly ? null : column(sx, z, dependencies);
			if (sample != null && sample.height() >= end - 1e-5)
				return new Sample((float) Math.min(ray, sample.height()), sample.color(), sample.flags());
			ray = Math.min(ray - 1e-4, end - 1e-4);
		}
		return null;
	}

	private Sample column(int x, int z, Set<ColumnId> dependencies) {
		var chunk = new ColumnId(level.dimension(), ChunkPos.pack(x >> 4, z >> 4));
		dependencies.add(chunk);
		Sample[] snapshot = snapshots.get(chunk);
		if (snapshot != null) return snapshot[(z & 15) * 16 + (x & 15)];
		long key = ChunkPos.pack(x, z);
		var cache = estimates.get();
		Sample cached = cache.get(key);
		if (cached != null) return cached;
		var generator = level.getChunkSource().getGenerator();
		int floor = generator.getBaseHeight(x, z, Heightmap.Types.OCEAN_FLOOR_WG, level, level.getChunkSource().randomState());
		int sea = layout.seaLevelAt(x, z, generator.getSeaLevel());
		boolean water = floor <= sea;
		int top = Math.max(floor, sea);
		var biome = biomes.get().getNoiseBiome(x >> 2, top >> 2, z >> 2).value();
		int color = generator instanceof dev.vanadium.space.BodyChunkGenerator body && !body.definition.atmosphere()
			? body.definition.material().color : PlanetMap.color(biome, x, z, top - sea, water, sea - floor);
		Sample sample = new Sample(top - layout.centerY - 0.5F, color,
			(water ? PlanetSurface.WATER : 0) | (biome.getBaseTemperature() <= 0.15F ? PlanetSurface.COLD : 0));
		cache.put(key, sample);
		trim(cache, 8192);
		return sample;
	}

	private static void trim(LinkedHashMap<?, ?> map, int size) { while (map.size() > size) map.pollFirstEntry(); }

	private TerrainResolver.Frame chart(ColumnId column) {
		var chunk = ChunkPos.unpack(column.chunk());
		var resolver = TerrainStorage.of(level.getServer()).bindings(column.dimension());
		return resolver == null ? null : resolver.frameAt(GlobalPos.of(column.dimension(), new BlockPos(chunk.getMiddleBlockX(), 0, chunk.getMiddleBlockZ())));
	}

	private void indexSurface(ColumnId id, Sample[] data) {
		if (body == null) {
			for (var sample : data) maximumExact = Math.max(maximumExact, sample.height());
		} else {
			var frame = Objects.requireNonNull(chart(id), "Orbital patch without a saved binding");
			var roof = GeneratedSurface.roof(frame, ChunkPos.unpack(id.chunk), data);
			if (roof == null) roofs.remove(id);
			else roofs.put(id, roof);
		}
	}

	private ColumnId readColumn(DataInputStream in) throws IOException {
		var dimension = body == null ? level.dimension() : ResourceKey.create(Registries.DIMENSION, Identifier.parse(in.readUTF()));
		return new ColumnId(dimension, in.readLong());
	}

	private void writeColumn(DataOutputStream out, ColumnId column) throws IOException {
		if (body != null) out.writeUTF(column.dimension.identifier().toString());
		out.writeLong(column.chunk);
	}
	private void savePeriodically() {
		if (changed && System.nanoTime() - lastSave > 30_000_000_000L) writeCache();
	}
	private void readCache() {
		if (!Files.isRegularFile(file)) return;
		try (DataInputStream in = new DataInputStream(new GZIPInputStream(Files.newInputStream(file)))) {
			int format = in.readInt();
			if ((body == null ? format != 0x43505332 : format != 0x43505333 && format != 0x43505334) || in.readLong() != level.getSeed()
				|| in.readInt() != layout.radius || in.readInt() != layout.centerY || in.readInt() != layout.edgeRounding()) return;
			int count = in.readInt();
			if (count < 0 || count > MAX_SNAPSHOTS) return;
			for (int i = 0; i < count; i++) {
				var key = readColumn(in);
				Sample[] data = new Sample[256];
				for (int j = 0; j < 256; j++) {
					float h = in.readFloat();
					int packed = in.readInt();
					if (!Float.isFinite(h) || Math.abs(h) > 2_000_000) throw new IOException("Invalid cached surface");
					data[j] = new Sample(h, packed & 0xffffff, packed >>> 24);
				}
				snapshots.put(key, data);
				indexSurface(key, data);
			}
			// Earlier bank caches captured the same authoritative columns but estimated remnants as new bodies.
			if (format == 0x43505333) { changed = true; return; }
			int countTiles = in.readInt();
			if (countTiles < 0 || countTiles > PlanetSurface.MAX_TILES) throw new IOException("Cached tile count");
			for (int i = 0; i < countTiles; i++) {
				Key key = Key.of(in.readInt());
				Tile tile = Tile.decode(key.id(), in.readNBytes(PlanetSurface.TILE_BYTES));
				int countChunks = in.readInt();
				if (countChunks < 0 || countChunks > 65536) throw new IOException("Cached dependency count");
				Set<ColumnId> chunks = new HashSet<>();
				for (int j = 0; j < countChunks; j++) chunks.add(readColumn(in));
				tiles.put(key, new Entry(tile, Set.copyOf(chunks)));
			}
		} catch (IOException | IllegalArgumentException e) {
			snapshots.clear();
			roofs.clear();
			tiles.clear();
			LoggerFactory.getLogger("vanadium").warn("Rebuilding unreadable orbital cache: {}", e.toString());
		}
	}
	private void writeCache() {
		if (!changed) return;
		try {
			Files.createDirectories(file.getParent());
			Path pending = file.resolveSibling(file.getFileName() + ".tmp");
			try (DataOutputStream out = new DataOutputStream(new GZIPOutputStream(Files.newOutputStream(pending)))) {
				out.writeInt(body == null ? 0x43505332 : 0x43505334); out.writeLong(level.getSeed());
				out.writeInt(layout.radius); out.writeInt(layout.centerY); out.writeInt(layout.edgeRounding());
				out.writeInt(snapshots.size());
				for (var entry : snapshots.entrySet()) {
					writeColumn(out, entry.getKey());
					for (Sample sample : entry.getValue()) {
						out.writeFloat(sample.height());
						out.writeInt(sample.flags() << 24 | sample.color());
					}
				}
				out.writeInt(tiles.size());
				for (var entry : tiles.entrySet()) {
					out.writeInt(entry.getKey().id());
					out.write(entry.getValue().tile.encode());
					out.writeInt(entry.getValue().chunks.size());
					for (var id : entry.getValue().chunks) writeColumn(out, id);
				}
			}
			Files.move(pending, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
			changed = false;
			lastSave = System.nanoTime();
		} catch (IOException e) { LoggerFactory.getLogger("vanadium").warn("Could not save orbital cache", e); }
	}
}
