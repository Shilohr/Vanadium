package dev.vanadium.terrain;

import dev.vanadium.cube.SeamLayout;
import dev.vanadium.migration.DurableFiles;
import dev.vanadium.space.BodyChunkGenerator;
import dev.vanadium.space.CelestialWorld;
import dev.vanadium.space.SolarWorld;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** One writer under Minecraft's world save lock. Readers only see complete, durably published layouts. */
public final class TerrainStorage {
	public interface Holder { TerrainStorage vanadium$terrainStorage(); }
	private record Index(Map<String, TerrainManifest> manifests, Map<ResourceKey<Level>, TerrainResolver> containers) {}

	private final Path root;
	private final Path path;
	private volatile Index index;
	private boolean publicationFailed;
	// Server-thread only, scoped to this open save. The published index is independent of residency.
	private final Map<TerrainProjection.Read, Set<TerrainView>> viewers = new HashMap<>();
	final TerrainSky sky = new TerrainSky();
	final Map<net.minecraft.world.entity.Entity, TerrainResolver.Frame> crossings = new java.util.LinkedHashMap<>();

	public TerrainStorage(Path saveRoot) throws IOException {
		root = saveRoot.toAbsolutePath().normalize();
		path = root.resolve("vanadium/terrain-bindings.nbt");
		CompoundTag tag;
		try {
			tag = NbtIo.readCompressed(path, NbtAccounter.unlimitedHeap());
		} catch (NoSuchFileException absent) {
			index = new Index(Map.of(), Map.of());
			return;
		}
		try {
			if (tag.getIntOr("version", -1) != 1) throw new IOException("Unknown terrain index version: " + path);
			var layouts = new TreeMap<String, TerrainManifest>();
			for (var entry : tag.getList("terrains").orElseThrow()) {
				var layout = TerrainManifest.load(entry.asCompound().orElseThrow());
				if (layouts.putIfAbsent(layout.terrain(), layout) != null) throw new IOException("Duplicate lattice: " + layout.terrain());
			}
			index = index(layouts);
			// A prior directory force may have failed after rename. Finish it before serving the visible index.
			DurableFiles.forceAncestors(root, path.getParent());
		} catch (RuntimeException malformed) {
			throw new IOException("Invalid terrain bindings in " + path, malformed);
		}
	}

	public static TerrainStorage of(MinecraftServer server) { return ((Holder) server).vanadium$terrainStorage(); }

	/** Moving to an unbound page can mount a level. Finish after vanilla's iteration over ticking levels. */
	public static void finishMovement(MinecraftServer server) {
		var store = of(server);
		if (store.crossings.isEmpty()) return;
		var moves = new java.util.LinkedHashMap<>(store.crossings);
		store.crossings.clear();
		moves.forEach(TerrainMovement::crossContainer);
	}

	public @Nullable TerrainResolver bindings(ResourceKey<Level> dimension) {
		return index.containers.get(dimension);
	}

	public @Nullable TerrainManifest manifest(String terrain) { return index.manifests.get(terrain); }

	public List<ResourceKey<Level>> pageContainers(String terrain) {
		var layout = manifest(terrain);
		return layout == null ? List.of() : layout.pages().stream().map(p -> p.container().dimension()).distinct().toList();
	}

	/** Adopt the actual loaded generators' addresses. Nothing in regions, player data or source receipts is relocated. */
	public void retainLegacy(MinecraftServer server, Iterable<ServerLevel> levels) {
		if (SeamLayout.of(server.overworld()) == null) return;
		boolean solar = SolarWorld.draft(server.overworld()) != null;
		var additions = new ArrayList<TerrainManifest>();
		for (var level : levels) {
			var layout = SeamLayout.of(level);
			if (layout == null) continue;
			var dimension = level.dimension();
			String terrain;
			TerrainEnvelope envelope = null;
			if (dimension == Level.OVERWORLD) terrain = "body/home";
			else if (dimension == Level.NETHER) terrain = "nether/home";
			else if (dimension == CelestialWorld.MOON) terrain = solar ? "legacy/moon" : "body/moon";
			else if (level.getChunkSource().getGenerator() instanceof dev.vanadium.worldgen.CubeSettings.Holder holder
					&& holder.vanadium$planet() != null && dimension == SolarWorld.dimension(layout.body.id())) {
				terrain = "body/" + layout.body.id();
			}
			else if (level.getChunkSource().getGenerator() instanceof BodyChunkGenerator body && dimension == SolarWorld.dimension(body.definition.id())) {
				terrain = "body/" + body.definition.id();
				envelope = new TerrainEnvelope(body.definition.radius(), body.definition.rounding());
			} else continue;
			var container = new TerrainResolver.Container(dimension, level.getMinY(), level.getMaxY());
			var legacy = new TerrainResolver.Legacy(container, LegacyTerrainLayout.capture(terrain, layout));
			var existing = manifest(terrain);
			if (existing == null) additions.add(new TerrainManifest(terrain, legacy, TerrainBank.GRID, TerrainBank.MARGIN, List.of(), envelope));
			else if (!legacy.equals(existing.legacy()) || existing.generation() != null && !existing.generation().equals(envelope))
				throw new IllegalStateException("Generator disagrees with saved terrain binding: " + terrain);
		}
		if (!additions.isEmpty()) try { publish(additions); }
		catch (IOException error) { throw new UncheckedIOException(error); }
	}

	/** A missing owner in a procedural body requests a new bank, never a reinterpretation of legacy coordinates. */
	public synchronized TerrainResolver.Frame bind(String terrain, TerrainAddress.Cell cell) {
		var layout = manifest(terrain);
		if (layout == null || layout.legacy() == null) throw new IllegalStateException("Missing original layout for " + terrain);
		var resolver = bindings(layout.legacy().container().dimension());
		var owner = resolver.owner(cell);
		if (owner != null) return owner;
		if (layout.generation() == null || !TerrainBank.GRID.equals(layout.grid()) || layout.margin() != TerrainBank.MARGIN)
			throw new IllegalArgumentException("No generated placement for " + terrain + " at " + cell);
		var bank = TerrainBank.containing(terrain, layout.grid().locate(cell).page());
		if (bindings(bank.dimension()) != null) throw new IllegalStateException("Incomplete terrain bank: " + bank);
		var pages = new ArrayList<>(layout.pages());
		pages.addAll(bank.pages(layout.legacy()));
		var expanded = new TerrainManifest(terrain, layout.legacy(), layout.grid(), layout.margin(), pages, layout.generation());
		try { publish(List.of(expanded)); }
		catch (IOException error) { throw new UncheckedIOException(error); }
		return java.util.Objects.requireNonNull(bindings(bank.dimension()).owner(cell), "New bank does not own the requested cell");
	}

	void watch(MinecraftServer server, TerrainProjection.Read read, TerrainView viewer) {
		viewers.computeIfAbsent(read, key -> {
			key.level(server).getChunkSource().addTicketWithRadius(dev.vanadium.VanadiumMod.TERRAIN_VIEW_TICKET, key.chunk(), 0);
			return new HashSet<>();
		}).add(viewer);
	}

	void unwatch(MinecraftServer server, TerrainProjection.Read read, TerrainView viewer) {
		var watchers = viewers.get(read);
		if (watchers != null && watchers.remove(viewer) && watchers.isEmpty()) {
			viewers.remove(read);
			read.level(server).getChunkSource().removeTicketWithRadius(dev.vanadium.VanadiumMod.TERRAIN_VIEW_TICKET, read.chunk(), 0);
		}
	}

	public static void changed(ServerLevel level, ChunkPos chunk, boolean light) {
		var storage = of(level.getServer());
		if (storage == null || !level.getServer().isSameThread() || storage.viewers.isEmpty()) return;
		var read = new TerrainProjection.Read(level.dimension(), chunk);
		var watchers = storage.viewers.get(read);
		if (watchers != null) for (var viewer : watchers) viewer.changed(read, light);
	}

	/** Only connections with a read ticket on this canonical column are candidates for remote pairing. */
	public static void updateRemoteObservers(Entity root, ChunkMap.TrackedEntity tracker) {
		var level = (ServerLevel) root.level();
		var store = of(level.getServer());
		if (store == null || store.viewers.isEmpty()) return;
		var watchers = store.viewers.get(new TerrainProjection.Read(level.dimension(), root.chunkPosition()));
		// updatePlayer can refresh a moving observer's subscriptions.
		if (watchers != null) for (var view : List.copyOf(watchers)) view.updateRemote(tracker, level);
	}

	/** The storage bank's dimension does not determine its portal scale or fracture history. */
	public static ServerLevel terrainLevel(ServerLevel level) {
		var storage = of(level.getServer());
		if (storage == null) return level;
		var snapshot = storage.index;
		var resolver = snapshot.containers.get(level.dimension());
		if (resolver == null) return level;
		var legacy = resolver.legacy();
		if (legacy != null) {
			// Environmental attributes are sampled in ServerLevel's constructor, before the native
			// level has been inserted into the server map. It already is the correct instance.
			if (legacy.container().dimension() == level.dimension()) return level;
			var original = level.getServer().getLevel(legacy.container().dimension());
			if (original == null) throw new IllegalStateException("Missing legacy terrain level: " + legacy.container().dimension());
			return original;
		}
		if (level.dimension() != Level.NETHER && snapshot.containers.get(Level.NETHER) == resolver)
			return level.getServer().getLevel(Level.NETHER);
		if (level.dimension() != Level.OVERWORLD && snapshot.containers.get(Level.OVERWORLD) == resolver)
			return level.getServer().overworld();
		return level;
	}

	/** A single publication can add a group of pages or all the retained legacy bindings of a converted save. */
	public synchronized void publish(Collection<TerrainManifest> layouts) throws IOException {
		if (publicationFailed) throw new IOException("Reopen the world to verify terrain bindings after a failed publication");
		var next = new TreeMap<>(index.manifests);
		for (var layout : layouts) {
			var previous = next.put(layout.terrain(), layout);
			if (previous != null && !layout.extendsLayout(previous))
				throw new IllegalArgumentException("Cannot move or remove published terrain: " + layout.terrain());
		}
		if (next.equals(index.manifests)) return;
		var validated = index(next);
		var records = new ListTag();
		next.values().forEach(layout -> records.add(layout.save()));
		var data = new CompoundTag();
		data.putInt("version", 1);
		data.put("terrains", records);
		try {
			DurableFiles.publish(root, path, staging -> NbtIo.writeCompressed(data, staging));
		} catch (IOException error) {
			publicationFailed = true;
			throw error;
		}
		index = validated;
	}

	private static Index index(Map<String, TerrainManifest> layouts) {
		var dimensions = new HashMap<ResourceKey<Level>, TerrainResolver>();
		for (var layout : layouts.values()) {
			var resolver = layout.resolver();
			var containers = new HashMap<ResourceKey<Level>, TerrainResolver.Container>();
			if (layout.legacy() != null) containers.put(layout.legacy().container().dimension(), layout.legacy().container());
			for (var page : layout.pages()) {
				var container = page.container();
				var previous = containers.putIfAbsent(container.dimension(), container);
				if (previous != null && !previous.equals(container))
					throw new IllegalArgumentException("Inconsistent build height for " + container.dimension());
			}
			for (var dimension : containers.keySet())
				if (dimensions.putIfAbsent(dimension, resolver) != null)
					throw new IllegalArgumentException("Container belongs to two terrain lattices: " + dimension);
		}
		return new Index(Map.copyOf(layouts), Map.copyOf(dimensions));
	}
}
