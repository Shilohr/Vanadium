package dev.vanadium.space;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.vanadium.VanadiumMod;
import dev.vanadium.cube.SeamLayout;
import dev.vanadium.migration.DurableFiles;
import dev.vanadium.mixin.space.MinecraftServerAccessor;
import dev.vanadium.network.CubeNetworking.SolarPayload;
import dev.vanadium.space.simulation.BodyDefinition;
import dev.vanadium.space.simulation.PendingImpactIds;
import dev.vanadium.space.simulation.SimulationJson;
import dev.vanadium.space.simulation.SolarSave;
import dev.vanadium.space.simulation.SolarSimulation;
import dev.vanadium.space.simulation.SystemDefinition;
import dev.vanadium.terrain.TerrainStorage;
import dev.vanadium.terrain.TerrainAddress.Cell;
import dev.vanadium.terrain.TerrainFace;
import dev.vanadium.terrain.TerrainResolver;
import dev.vanadium.worldgen.CubeClimate;
import dev.vanadium.worldgen.CubeSettings;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.registries.Registries;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.level.storage.DerivedLevelData;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.storage.LevelData.RespawnData;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/** World-save anchor, independent of whether the physical home body still exists. */
public final class SolarWorld {
	static final ResourceKey<Level> REFUGE = ResourceKey.create(Registries.DIMENSION,
		Identifier.fromNamespaceAndPath("vanadium_worlds", "refuge"));
	private static final Map<MinecraftServer, SolarWorld> WORLDS = new WeakHashMap<>();
	private final MinecraftServer server;
	private final Path path;
	private final SolarSave writer = new SolarSave();
	private final SolarSimulation simulation;
	private final DynamicCelestialSystem system;
	private final TerrainLineage terrain;
	private final EntityLineage entities;
	private final Map<String, BodyDefinition> definitions = new java.util.concurrent.ConcurrentHashMap<>();
	private double lastClock, requested;
	private long applied;
	private boolean unverifiedSources;
	private boolean moonOrbitRepaired;

	private SolarWorld(MinecraftServer server, SystemDefinition initial) {
		this.server = server;
		var saveRoot = server.getWorldPath(LevelResource.ROOT);
		path = saveRoot.resolve("vanadium/solar-state.json");
		JsonObject root = new JsonObject();
		try {
			if (Files.exists(path)) {
				try (var reader = Files.newBufferedReader(path)) {
					root = JsonParser.parseReader(reader).getAsJsonObject();
				}
				lastClock = root.get("clock").getAsDouble();
				requested = root.get("requested").getAsDouble();
				applied = root.get("applied").getAsLong();
				moonOrbitRepaired = root.has("moon_orbit_repaired") && root.get("moon_orbit_repaired").getAsBoolean();
				var saved = root.getAsJsonObject("simulation");
				var repaired = PendingImpactIds.repair(saved, applied);
				simulation = SimulationJson.simulation(saved);
				if (!repaired.isEmpty()) {
					EntityLineage.checkPendingTargets(path.getParent(), simulation, applied, repaired);
					// Commit the corrected IDs with the old cursor before any terrain or entity writes.
					DurableFiles.publish(saveRoot, path, root.toString().getBytes(StandardCharsets.UTF_8));
				}
				// The normal startup save commits this change before the first tick or player join.
				if (!root.has("moon_orbit_repair_version") && simulation.upgradeMoonOrbit(moonOrbitRepaired))
					moonOrbitRepaired = true;
			} else {
				simulation = new SolarSimulation(initial);
				lastClock = CelestialWorld.clockTicks(server.overworld());
				requested = 0;
			}
		} catch (IOException e) { throw new UncheckedIOException(e); }
		system = new DynamicCelestialSystem(simulation);
		terrain = new TerrainLineage(this);
		terrain.readClocks(root.getAsJsonObject("terrain_clocks"));
		entities = new EntityLineage(this, server);
		for (var body : initial.bodies()) definitions.put(body.id(), body);
		for (var event : simulation.events()) {
			for (var output : event.remnants()) definitions.put(output.id(), output.definition);
			terrain.register(event);
		}
	}

	public static SolarWorld of(MinecraftServer server) { return WORLDS.get(server); }
	MinecraftServer server() { return server; }
	public static SystemDefinition draft(ServerLevel level) {
		var generator = level.getChunkSource().getGenerator();
		return generator instanceof SystemDefinition.Holder holder ? holder.vanadium$solarSystem() : null;
	}
	public DynamicCelestialSystem system() { return system; }
	public SolarSimulation simulation() { return simulation; }
	public TerrainLineage terrain() { return terrain; }
	public boolean catchingUp() { return requested - simulation.ticks() > 1; }
	public BodyDefinition definition(String id) {
		var body = definitions.get(id);
		if (body == null) throw new IllegalArgumentException("Unknown terrain body " + id);
		return body;
	}

	public static ResourceKey<Level> dimension(String body) {
		return body.equals("home") ? Level.OVERWORLD : ResourceKey.create(Registries.DIMENSION,
			Identifier.fromNamespaceAndPath("vanadium_worlds", "body/" + body));
	}

	/** Mount saved cube worlds before pre-generation. Bodies without entries are mounted
	 * by the simulation at server start using their original procedural generator. */
	public static void mountPlanets(MinecraftServer server) {
		var initial = draft(server.overworld());
		if (initial == null) return;
		var home = (NoiseBasedChunkGenerator) server.overworld().getChunkSource().getGenerator();
		var worlds = ((CubeSettings.Holder) (Object) home).vanadium$planetWorlds();
		for (var body : initial.bodies()) {
			var settings = worlds.get(body.id());
			if (settings == null) continue;
			var key = dimension(body.id());
			if (server.getLevel(key) != null) throw new IllegalStateException("Duplicate planet dimension: " + key);
			// SeamRandomState installs mutable climate rules. Never share the Overworld's biome source.
			var parameters = ((CubeClimate.Source) home.getBiomeSource()).vanadium$parameters();
			var generator = new NoiseBasedChunkGenerator(MultiNoiseBiomeSource.createFromList(parameters), home.generatorSettings());
			var holder = (CubeSettings.Holder) (Object) generator;
			holder.vanadium$setSettings(settings);
			holder.vanadium$setPlanet(body);
			var type = server.registryAccess().lookupOrThrow(Registries.DIMENSION_TYPE)
				.getOrThrow(VanadiumMod.cubeOverworldType(settings.columnMinY()));
			mount(server, key, new LevelStem(type, generator), BiomeManager.obfuscateSeed(body.seed()));
		}
	}

	public ServerLevel ensureLevel(String id) {
		ServerLevel existing = server.getLevel(dimension(id));
		if (existing != null) return existing;
		var level = createLevel(id);
		TerrainStorage.of(server).retainLegacy(server, List.of(level));
		return level;
	}

	private ServerLevel createLevel(String id) {
		return createLevel(id, dimension(id));
	}

	/** Resolve before loading the chunk. A restart mounts the same banks before recovering entities or admitting players. */
	public TerrainResolver.Frame terrainAt(String id, Cell cell) {
		var original = ensureLevel(id);
		var storage = TerrainStorage.of(server);
		var bindings = storage.bindings(original.dimension());
		if (bindings == null) throw new IllegalStateException("No terrain binding for " + id);
		var owner = bindings.owner(cell);
		if (owner == null) {
			if (!server.isSameThread()) throw new IllegalStateException("Bank allocation off the server thread");
			owner = storage.bind("body/" + id, cell);
		}
		if (server.getLevel(owner.container().dimension()) == null) createLevel(id, owner.container().dimension());
		return owner;
	}

	/** Highest collision surface in the actual upright column, including builds above the procedural crust. */
	public @Nullable GlobalPos surfaceAt(String id, TerrainFace face, long u, long v) {
		var storage = TerrainStorage.of(server);
		var nativeLevel = ensureLevel(id);
		long cursor = Long.MAX_VALUE;
		while (cursor >= 0) {
			var bindings = storage.bindings(nativeLevel.dimension());
			var bands = bindings.skyBands(face, u, v);
			var extent = bindings.generation();
			long unknown = extent == null ? -1 : extent.highestUnbound(face, u, v, bands);
			for (var band : bands.reversed()) {
				if (band.bottom() > cursor) continue;
				if (unknown > band.top()) break;
				var level = server.getLevel(band.frame().container().dimension());
				var chunk = level.getChunk(band.x() >> 4, band.z() >> 4);
				var type = Heightmap.Types.MOTION_BLOCKING_NO_LEAVES;
				int y = Math.min(chunk.getHeight(type, band.x() & 15, band.z() & 15), band.maxY());
				for (; y >= band.minY(); y--) {
					var pos = new BlockPos(band.x(), y, band.z());
					if (type.isOpaque().test(chunk.getBlockState(pos))) return GlobalPos.of(level.dimension(), pos);
				}
				cursor = band.bottom() - 1;
			}
			if (unknown < 0) return null;
			terrainAt(id, face.toLocal(new Cell(u, unknown, v)));
		}
		return null;
	}

	private ServerLevel createLevel(String id, ResourceKey<Level> key) {
		if (!server.isSameThread()) throw new IllegalStateException("Terrain containers must be registered before worker generation: " + id);
		var body = definition(id);
		var biome = server.registryAccess().lookupOrThrow(Registries.BIOME).getOrThrow(body.atmosphere() ? Biomes.PLAINS : Biomes.THE_VOID);
		var type = (body.atmosphere() ? server.overworld() : server.getLevel(CelestialWorld.MOON)).dimensionTypeRegistration();
		var generator = new BodyChunkGenerator(biome, body, key == dimension(id) ? java.util.Optional.empty() : java.util.Optional.of(key));
		generator.attach(this);
		return mount(server, key, new LevelStem(type, generator), body.seed());
	}

	private static ServerLevel mount(MinecraftServer server, ResourceKey<Level> key, LevelStem stem, long seed) {
		var access = (MinecraftServerAccessor) server;
		var level = new ServerLevel(server, access.vanadium$executor(), access.vanadium$storage(),
			new DerivedLevelData(server.getWorldData(), server.getWorldData().overworldData()),
			key, stem, false, seed, List.of(), false);
		access.vanadium$levels().put(key, level);
		SeamLayout.registerServerLevel(level);
		return level;
	}

	/** A normal, persistent flat level outside the ephemeris. Never resurrect a body or thaw its archive. */
	private ServerLevel refuge() {
		var existing = server.getLevel(REFUGE);
		if (existing != null) return existing;
		var flat = server.registryAccess().lookupOrThrow(Registries.WORLD_PRESET).getOrThrow(WorldPresets.FLAT);
		return mount(server, REFUGE, flat.value().overworld().orElseThrow(), server.overworld().getSeed());
	}

	private RespawnData refugeSpawn(RespawnData source) {
		var level = refuge();
		int x = Math.floorMod(source.pos().getX() + 16, 32) - 16;
		int z = Math.floorMod(source.pos().getZ() + 16, 32) - 16;
		level.getChunk(x >> 4, z >> 4);
		var feet = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, new BlockPos(x, 0, z));
		return RespawnData.of(REFUGE, feet, source.yaw(), source.pitch());
	}

	public static void register() {
		ServerChunkEvents.CHUNK_LOAD.register((level, chunk, generated) -> {
			if (level.getChunkSource().getGenerator() instanceof BodyChunkGenerator generator) {
				var world = of(level.getServer());
				if (world != null) world.terrain.restorePointsOfInterest(level, chunk, generator);
			}
		});
		ServerLifecycleEvents.SERVER_STARTED.register(server -> {
			var initial = draft(server.overworld());
			if (initial == null) {
				TerrainStorage.of(server).retainLegacy(server, server.getAllLevels());
				return;
			}
			var world = new SolarWorld(server, initial);
			WORLDS.put(server, world);
			world.terrain.freezeSources();
			CelestialWorld.install(server, world.system);
			SeamLayout.of(server.overworld()).configureBody(initial.body("home"));
			// Recreate every previously allocated identity before loading saved player dimensions.
			for (var body : world.definitions.values()) if (body.landable() && server.getLevel(dimension(body.id())) == null)
				world.createLevel(body.id());
			TerrainStorage.of(server).retainLegacy(server, server.getAllLevels());
			for (var body : world.definitions.values()) {
				for (var dimension : TerrainStorage.of(server).pageContainers("body/" + body.id())) {
					if (server.getLevel(dimension) == null) world.createLevel(body.id(), dimension);
				}
			}
			// This also repairs 0.5.5 worlds whose terminal impact was already acknowledged.
			if (world.simulation.bodies().stream().noneMatch(b -> b.definition.landable())
				|| Files.isDirectory(((MinecraftServerAccessor) server).vanadium$storage().getDimensionPath(REFUGE))) world.refuge();
			world.entities.recover();
			world.finishImpacts();
			world.remapWorldSpawn();
			world.save();
		});
		ServerTickEvents.END_SERVER_TICK.register(server -> {
			var world = of(server);
			if (world != null) world.tick();
		});
		ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
			var world = of(server);
			if (world != null) world.save();
		});
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
			var world = WORLDS.remove(server);
			if (world != null) world.terrain.close();
		});
	}

	private void tick() {
		double clock = CelestialWorld.clockTicks(server.overworld());
		double delta = clock - lastClock;
		if (delta >= 0) requested += delta;
		// Changing the clock label backwards never reverses destruction, inventories or terrain.
		lastClock = clock;
		long sequence = simulation.sequence();
		long deadline = System.nanoTime() + 4_000_000;
		simulation.advanceTo(requested, 8192, () -> System.nanoTime() >= deadline);
		if (simulation.sequence() > applied) {
			var impacts = simulation.events().stream().filter(event -> event.sequence() > applied).toList();
			// A shutdown save must not publish post-impact physics before its source writes have been verified.
			unverifiedSources = true;
			try { RetirementWrites.flush(server, impacts); }
			catch (IOException error) { throw new UncheckedIOException(error); }
			unverifiedSources = false;
			for (var event : impacts) {
				for (var output : event.remnants()) definitions.put(output.id(), output.definition);
				terrain.retire(event, server.overworld().getGameTime());
				terrain.register(event);
			}
			save(); // Write-ahead receipt, including the exact post-impact state.
			terrain.freezeSources();
			finishImpacts();
		}
		var retiredLevels = migrateRetiredEntities();
		entities.tick(retiredLevels);
		if (server.getTickCount() % 20 == 0 || sequence != simulation.sequence()) {
			save();
			broadcast();
		}
	}

	private void finishImpacts() {
		for (var event : simulation.events()) if (event.sequence() > applied) {
			// A ricochet only changes physics. Its journal already contains everything needed for replay.
			if (event.keepsTerrain()) {
				applied = event.sequence();
				continue;
			}
			for (var source : event.sources()) if (source.definition.landable()) ensureLevel(source.id());
			for (var output : event.remnants()) if (output.definition.landable()) ensureLevel(output.id());
			broadcast();
			migrateRetiredEntities();
			remapWorldSpawn();
			for (var player : server.getPlayerList().getPlayers()) remapPlayerSpawn(player);
			server.saveEverything(false, true, true);
			applied = event.sequence();
			save();
		}
	}

	private void remapWorldSpawn() {
		var spawn = server.overworld().getRespawnData();
		var resolved = resolveSpawn(spawn);
		if (!spawn.equals(resolved)) server.overworld().setRespawnData(resolved);
	}

	/** Keep the exact bed, anchor or /spawnpoint cell. Vanilla decides if the player can still use it. */
	public void remapPlayerSpawn(ServerPlayer player) {
		var config = player.getRespawnConfig();
		if (config == null) return;
		var point = config.respawnData();
		var source = server.getLevel(point.dimension());
		if (source == null || !retired(source)) return;
		var link = terrain.resolve(point.globalPos());
		RespawnData resolved;
		if (link.equals(point.globalPos())) {
			resolved = resolveSpawn(point);
		} else {
			var from = terrain.bindings(source).frameAt(point.globalPos());
			var to = terrain.bindings(server.getLevel(link.dimension())).frameAt(link);
			float yaw = point.yaw(), pitch = point.pitch();
			if (from != null && to != null && from.coordinates().face() != to.coordinates().face()) {
				var look = from.coordinates().lookTo(to.coordinates(), yaw, pitch);
				yaw = look.y;
				pitch = look.x;
			}
			resolved = RespawnData.of(link.dimension(), link.pos(), yaw, pitch);
		}
		if (!point.equals(resolved)) player.setRespawnPosition(new ServerPlayer.RespawnConfig(resolved, config.forced()), false);
	}

	public RespawnData resolveSpawn(RespawnData point) {
		ServerLevel old = server.getLevel(point.dimension());
		if (old == null || !retired(old)) return point;
		var layout = SeamLayout.of(TerrainStorage.terrainLevel(old));
		var frame = terrain.bindings(old).frameAt(point.globalPos());
		// Vanilla accepts world and personal spawn points in the gaps between terrain charts.
		var location = frame == null ? null
			: terrain.forward(layout.body.id(), frame.coordinates().localPoint(Vec3.atCenterOf(point.pos())));
		var body = location == null ? null : simulation.body(location.body());
		if (body == null || !body.definition.landable()) {
			body = simulation.bodies().stream().filter(b -> b.definition.landable())
				.max(java.util.Comparator.comparingDouble(b -> b.mass())).orElse(null);
			if (body == null) return refugeSpawn(point);
			location = new TerrainLineage.Location(body.id(), new Vec3(0, body.radius(), 0));
		}
		var cell = TerrainLineage.cell(location.local());
		var owner = terrainAt(body.id(), cell);
		var target = server.getLevel(owner.container().dimension());
		var pos = owner.coordinates().storage(cell);
		target.getChunk(pos);
		if (!target.getBlockState(pos).is(net.minecraft.tags.BlockTags.BEDS)) {
			var face = owner.coordinates().face();
			var column = face.fromLocal(cell);
			var surface = surfaceAt(body.id(), face, column.x(), column.z());
			if (surface != null) {
				var top = terrain.bindings(target).decode(surface).cell();
				var outward = face.toLocal(new Cell(0, 1, 0));
				var feet = top.offset(outward.x(), outward.y(), outward.z());
				var bindings = terrain.bindings(target);
				var next = bindings.generation() == null ? bindings.owner(feet) : terrainAt(body.id(), feet);
				if (next != null) return RespawnData.of(next.container().dimension(), next.coordinates().storage(feet), point.yaw(), point.pitch());
				return RespawnData.of(surface.dimension(), surface.pos().above(), point.yaw(), point.pitch());
			}
			pos = new BlockPos(pos.getX(), target.getMinY(), pos.getZ());
		}
		return RespawnData.of(target.dimension(), pos, point.yaw(), point.pitch());
	}

	private List<ServerLevel> migrateRetiredEntities() {
		// Migrating a passenger tree can open a destination level. Finish selecting the sources first.
		var retiredLevels = new ArrayList<ServerLevel>();
		for (var level : server.getAllLevels()) {
			if (retired(level) && terrainBody(level) != null) retiredLevels.add(level);
		}
		for (var level : retiredLevels) {
			var entities = new ArrayList<Entity>();
			level.getAllEntities().forEach(entities::add);
			for (var entity : entities) {
				this.entities.migrate(entity);
			}
		}
		return retiredLevels;
	}

	TeleportTransition survivingTransition(Entity entity) {
		var source = (ServerLevel) entity.level();
		var layout = SeamLayout.of(TerrainStorage.terrainLevel(source));
		var frame = terrain.bindings(source).frameAt(GlobalPos.of(source.dimension(), entity.blockPosition()));
		if (frame == null) {
			var spawn = resolveSpawn(RespawnData.of(source.dimension(), entity.blockPosition(), entity.getYRot(), entity.getXRot()));
			if (spawn.dimension().equals(source.dimension())) return null;
			return new TeleportTransition(server.getLevel(spawn.dimension()), Vec3.atBottomCenterOf(spawn.pos()),
				entity.getDeltaMovement(), spawn.yaw(), spawn.pitch(), SolarWorld::arrivedOnTerrain);
		}
		var from = frame.coordinates();
		Vec3 point = from.localPoint(entity.position());
		var location = terrain.forward(layout.body.id(), point);
		var destination = simulation.body(location.body());
		if (destination == null || !destination.definition.landable()) {
			destination = simulation.bodies().stream().filter(b -> b.definition.landable())
				.min(java.util.Comparator.comparingDouble(b -> b.position.distanceToSqr(system.toSpace(layout.body, point, simulation.ticks())))).orElse(null);
		}
		if (destination == null) {
			var spawn = refugeSpawn(RespawnData.of(source.dimension(), entity.blockPosition(), entity.getYRot(), entity.getXRot()));
			return new TeleportTransition(refuge(), Vec3.atBottomCenterOf(spawn.pos()), Vec3.ZERO,
				spawn.yaw(), spawn.pitch(), SolarWorld::arrivedOnTerrain);
		}
		Vec3 local = location.body().equals(destination.id()) ? location.local() : new Vec3(0, destination.radius() + 16, 0);
		var owner = terrainAt(destination.id(), TerrainLineage.cell(local));
		var to = owner.coordinates();
		var level = server.getLevel(owner.container().dimension());
		var look = from.lookTo(to, entity.getYRot(), entity.getXRot());
		return new TeleportTransition(level, to.storagePoint(local),
			from.vectorTo(to, entity.getDeltaMovement()), look.y, look.x, SolarWorld::arrivedOnTerrain);
	}

	/** Keep a passenger's pose in the root's destination chart, even when its seat crosses a fracture cut. */
	TeleportTransition passengerTransition(Entity root, TeleportTransition destination, Entity passenger) {
		var source = (ServerLevel) root.level();
		var from = terrain.bindings(source).frameAt(GlobalPos.of(source.dimension(), root.blockPosition()));
		var target = destination.newLevel();
		var binding = TerrainStorage.of(server).bindings(target.dimension());
		var to = binding == null ? null : binding.frameAt(GlobalPos.of(target.dimension(), BlockPos.containing(destination.position())));
		var offset = passenger.position().subtract(root.position());
		var velocity = passenger.getDeltaMovement();
		float yaw = passenger.getYRot(), pitch = passenger.getXRot();
		if (from != null && to != null) {
			var look = from.coordinates().lookTo(to.coordinates(), yaw, pitch);
			yaw = look.y;
			pitch = look.x;
			offset = from.coordinates().vectorTo(to.coordinates(), offset);
			velocity = from.coordinates().vectorTo(to.coordinates(), velocity);
		}
		return new TeleportTransition(target, destination.position().add(offset), velocity, yaw, pitch, SolarWorld::arrivedOnTerrain);
	}

	private static void arrivedOnTerrain(Entity entity) {
		((dev.vanadium.gravity.GravityEntityAccess) entity).vanadium$setSpaceFace(-1);
		entity.resetFallDistance();
	}

	static @Nullable String terrainBody(ServerLevel level) {
		var original = TerrainStorage.terrainLevel(level);
		var layout = SeamLayout.of(original);
		return layout != null && !layout.nether && original.dimension() == dimension(layout.body.id()) ? layout.body.id() : null;
	}

	public static boolean retired(ServerLevel level) {
		var world = of(level.getServer());
		var layout = world == null ? null : SeamLayout.of(TerrainStorage.terrainLevel(level));
		// The registry still contains the legacy moon container when a creation
		// draft omits that body. It must not tick an ephemeris identity that is absent.
		return world != null && layout != null && !layout.nether && !world.system.active(layout.body);
	}

	private SolarPayload payload() {
		var observers = new java.util.HashSet<String>();
		for (var p : server.getPlayerList().getPlayers()) {
			var layout = SeamLayout.of(TerrainStorage.terrainLevel(p.level()));
			if (layout != null) observers.add(layout.body.id());
		}
		return new SolarPayload(SimulationJson.write(simulation.networkSnapshot(observers)), lastClock);
	}

	public void send(ServerPlayer player) {
		ServerPlayNetworking.send(player, payload());
	}

	/** Publish the new motion and its one-time marker together, before looking for a landing. */
	boolean repairMoonOrbit() {
		if (moonOrbitRepaired || unverifiedSources || !simulation.repairMoonOrbit()) return false;
		moonOrbitRepaired = true;
		save();
		broadcast();
		return true;
	}

	private void broadcast() {
		var players = server.getPlayerList().getPlayers();
		if (players.isEmpty()) return;
		var payload = payload();
		for (var player : players) ServerPlayNetworking.send(player, payload);
	}

	public void save() {
		if (unverifiedSources) return;
		var root = new JsonObject();
		root.addProperty("version", 1);
		root.addProperty("clock", lastClock);
		root.addProperty("requested", requested);
		root.addProperty("applied", applied);
		if (moonOrbitRepaired) {
			root.addProperty("moon_orbit_repaired", true); // Older releases also recognize the repair.
			root.addProperty("moon_orbit_repair_version", 2);
		}
		root.add("terrain_clocks", terrain.clocks());
		try {
			// The receipt is only durable after its directory entry is forced; a rename alone can be lost.
			DurableFiles.publish(server.getWorldPath(LevelResource.ROOT), path, staging -> writer.write(staging, root, simulation));
		} catch (IOException e) { throw new UncheckedIOException(e); }
	}
}
