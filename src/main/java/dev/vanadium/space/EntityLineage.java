package dev.vanadium.space;

import dev.vanadium.migration.DurableFiles;
import dev.vanadium.mixin.space.MinecraftServerAccessor;
import dev.vanadium.space.simulation.SolarSimulation;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletionException;

/**
 * Retired terrain also owns unloaded entity records. Copy-on-write receipts preserve whole passenger trees;
 * an acknowledged source UUID can never be imported twice. Recovery checks the destination's durable record
 * before restoring an unacknowledged receipt. Player files retain their vanilla single-UUID save identity.
 */
final class EntityLineage {
	private record Chunk(String body, ResourceKey<Level> dimension, ChunkPos pos) {}
	private record Rider(ServerPlayer player, Entity seat, TeleportTransition arrival) {}
	private final SolarWorld world;
	private final MinecraftServer server;
	private final Path directory;
	private final Set<ResourceKey<Level>> scanned = new HashSet<>();
	private final Set<String> completed = new HashSet<>();
	private final Map<String, UUID> awaitingRider = new HashMap<>();
	private final ArrayDeque<Chunk> pending = new ArrayDeque<>();

	EntityLineage(SolarWorld world, MinecraftServer server) {
		this.world = world;
		this.server = server;
		directory = server.getWorldPath(LevelResource.ROOT).resolve("vanadium/entity-transfers");
	}

	/** The applied cursor follows entity persistence. A prior partial transfer into a shared ID cannot be reassigned by ID alone. */
	static void checkPendingTargets(Path solarDirectory, SolarSimulation simulation, long applied, Set<String> shared) throws IOException {
		for (var impact : simulation.events()) if (impact.sequence() > applied && !impact.keepsTerrain()) {
			for (var source : impact.sources()) {
				var directory = solarDirectory.resolve("entity-transfers").resolve(source.id());
				if (Files.notExists(directory)) continue;
				try (var files = Files.list(directory)) {
					for (var file : files.filter(p -> p.toString().endsWith(".nbt")).toList()) {
						var receipt = NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap());
						if (receipt.getString("target").filter(shared::contains).isPresent())
							throw new IOException("Ambiguous impact transfer into a shared body ID: " + file);
					}
				}
			}
		}
	}

	void recover() {
		if (Files.notExists(directory)) return;
		if (!Files.isDirectory(directory)) throw new IllegalStateException("Cannot read transfer directory " + directory);
		try (var files = Files.walk(directory)) {
			for (Path file : files.filter(p -> p.toString().endsWith(".nbt")).sorted().toList()) {
				var receipt = NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap());
				String source = receipt.getStringOr("source", "");
				CompoundTag data = receipt.getCompoundOrEmpty("entity");
				if (!receipt.getBooleanOr("done", false)) {
					String body = receipt.getString("target").orElse(null);
					var target = receipt.contains("target_dimension")
						? server.getLevel(receipt.read("target_dimension", Level.RESOURCE_KEY_CODEC).orElseThrow())
						: world.ensureLevel(receipt.getString("target").orElseThrow());
					if (target == null || (body == null ? target.dimension() != SolarWorld.REFUGE : !body.equals(SolarWorld.terrainBody(target))))
						throw new IOException("Missing terrain container for entity transfer " + file);
					if (receipt.contains("rider")) {
						if (!recoverRider(file, receipt, target, data)) continue;
					} else {
						recoverEntity(file, receipt, target, data);
					}
					receipt.putBoolean("done", true);
					write(file, receipt);
				}
				remember(source, data);
			}
		} catch (IOException e) { throw new UncheckedIOException(e); }
	}

	private void recoverEntity(Path file, CompoundTag receipt, ServerLevel target, CompoundTag data) throws IOException {
		Entity entity = load(data, target);
		if (entity == null) throw new IOException("Cannot recover entity transfer " + file);
		ChunkPos pos = ChunkPos.containing(entity.blockPosition());
		if (receipt.getIntOr("version", 1) == 1) {
			// Older versions allowed gameplay with a pending receipt. A missing record may have been consumed.
			if (!locatePlayedEntity(entity.getUUID(), target, pos))
				throw new IOException("Ambiguous legacy entity transfer " + file
					+ ": no surviving destination record. Restore or reconcile from a verified backup before playing.");
			return;
		}
		if (receipt.getIntOr("version", 1) != 2) throw new IOException("Unsupported entity receipt version: " + file);
		var existing = record(target, pos, entity.getUUID());
		if (existing != null) {
			if (!containsTree(existing, data)) throw new IOException("Incomplete passenger tree for " + file);
			return;
		}
		target.getChunk(entity.blockPosition());
		Entity live = target.getEntity(entity.getUUID());
		if (live == null && !target.tryAddFreshEntityWithPassengers(entity)) throw new IOException("Cannot install entity tree for " + file);
		persist(target, pos, save(live != null ? live : entity), receipt);
	}

	private boolean recoverRider(Path file, CompoundTag receipt, ServerLevel target, CompoundTag data) throws IOException {
		UUID rider = receipt.read("rider", UUIDUtil.CODEC).orElseThrow();
		var saved = playerData(rider);
		var vehicle = saved.getCompoundOrEmpty("RootVehicle");
		UUID seat = receipt.read("mount", UUIDUtil.CODEC).orElseThrow();
		if (vehicle.read("Attach", UUIDUtil.CODEC).filter(seat::equals).isEmpty())
			throw new IOException("Missing saved rider attachment for " + file);
		var root = vehicle.getCompoundOrEmpty("Entity");
		var dimension = saved.read("Dimension", Level.RESOURCE_KEY_CODEC).orElseThrow();
		if (dimension == target.dimension() && root.equals(data)) return true;
		if (dimension != receipt.read("source_dimension", Level.RESOURCE_KEY_CODEC).orElseThrow() || !containsTree(root, data))
			throw new IOException("Cannot verify player-owned vehicle for " + file);
		// Vanilla loads this tree from the player's file at login. A region copy would duplicate its cargo.
		awaitingRider.put(receipt.getString("source").orElseThrow() + "/" + data.read("UUID", UUIDUtil.CODEC).orElseThrow(), rider);
		return false;
	}

	private static Entity load(CompoundTag data, ServerLevel level) {
		return EntityType.loadEntityRecursive(TagValueInput.create(ProblemReporter.DISCARDING, level.registryAccess(), data),
			level, EntitySpawnReason.LOAD, entity -> entity);
	}

	private static CompoundTag save(Entity entity) {
		var output = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, entity.registryAccess());
		if (!entity.save(output)) throw new IllegalStateException("Cannot preserve retired entity " + entity.getUUID());
		return output.buildResult();
	}

	private void remember(String source, CompoundTag entity) {
		entity.read("UUID", net.minecraft.core.UUIDUtil.CODEC).ifPresent(id -> completed.add(source + "/" + id));
		for (var tag : entity.getListOrEmpty("Passengers")) if (tag instanceof CompoundTag passenger) remember(source, passenger);
	}

	private CompoundTag playerData(UUID rider) throws IOException {
		return NbtIo.readCompressed(server.getWorldPath(LevelResource.PLAYER_DATA_DIR).resolve(rider + ".dat"),
			NbtAccounter.unlimitedHeap());
	}

	void migrate(Entity entity) {
		if (entity.isRemoved() || entity.isPassenger()) return;
		var source = java.util.Objects.requireNonNull(SolarWorld.terrainBody((ServerLevel) entity.level()));
		var key = source + "/" + entity.getUUID();
		var waiting = awaitingRider.get(key);
		if (waiting != null && entity.getSelfAndPassengers().noneMatch(p -> p.getUUID().equals(waiting))) return;
		if (entity instanceof ServerPlayer) {
			var transition = world.survivingTransition(entity);
			if (transition != null) entity.teleport(transition);
			return;
		}
		if (!entity.getType().canSerialize()) {
			// Lightning and fishing hooks deliberately have no durable entity record. Normal
			// removal also clears a hook's owner; never silently drop a saveable passenger.
			for (var passenger : List.copyOf(entity.getPassengers())) {
				passenger.stopRiding();
				migrate(passenger);
			}
			entity.discard();
			return;
		}
		if (completed.contains(key)) {
			removeTree(entity);
			return;
		}
		var transition = world.survivingTransition(entity);
		if (transition == null) return;
		ServerLevel target = transition.newLevel();
		CompoundTag original = save(entity);
		TerrainBlockReferences.moveEntityTree(original, entity.level().dimension(), target.dimension(), world.terrain()::resolve);
		// Restore into the destination before changing either world's entity store.
		Entity copy = EntityType.loadEntityRecursive(TagValueInput.create(ProblemReporter.DISCARDING, target.registryAccess(), original),
			target, EntitySpawnReason.LOAD, loaded -> {
				var pose = loaded.getUUID().equals(entity.getUUID()) ? transition : world.passengerTransition(entity, transition, loaded);
				loaded.snapTo(pose.position(), pose.yRot(), pose.xRot());
				loaded.setDeltaMovement(pose.deltaMovement());
				loaded.resetFallDistance();
				return loaded;
			});
		if (copy == null) throw new IllegalStateException("Cannot remesh entity " + entity.getUUID());
		CompoundTag data = save(copy), receipt = new CompoundTag();
		receipt.putInt("version", 2);
		receipt.putString("source", source);
		String targetBody = SolarWorld.terrainBody(target);
		if (targetBody != null) receipt.putString("target", targetBody);
		if (targetBody == null || target.dimension() != SolarWorld.dimension(targetBody))
			receipt.store("target_dimension", Level.RESOURCE_KEY_CODEC, target.dimension());
		receipt.put("entity", data);
		receipt.putBoolean("done", false);
		Path file = directory.resolve(source).resolve(entity.getUUID() + ".nbt");
		var mounts = new HashMap<UUID, Entity>();
		copy.getSelfAndPassengers().forEach(mount -> mounts.put(mount.getUUID(), mount));
		var riders = new ArrayList<Rider>();
		for (var member : entity.getIndirectPassengers()) if (member instanceof ServerPlayer player) {
			var seat = java.util.Objects.requireNonNull(mounts.get(player.getVehicle().getUUID()));
			riders.add(new Rider(player, seat, world.passengerTransition(entity, transition, player)));
		}
		if (riders.size() == 1) {
			receipt.store("rider", UUIDUtil.CODEC, riders.getFirst().player().getUUID());
			receipt.store("mount", UUIDUtil.CODEC, riders.getFirst().seat().getUUID());
			receipt.store("source_dimension", Level.RESOURCE_KEY_CODEC, entity.level().dimension());
		}
		write(file, receipt);
		for (var rider : riders) rider.player().stopRiding();
		removeTree(entity);
		target.getChunk(copy.blockPosition());
		if (!target.tryAddFreshEntityWithPassengers(copy)) throw new IllegalStateException("Cannot install entity tree for " + file);
		for (var rider : riders) {
			var player = rider.player();
			if (player.teleport(rider.arrival()) == null || !player.startRiding(rider.seat(), true, false))
				throw new IllegalStateException("Cannot restore rider on " + file);
			rider.seat().positionRider(player);
		}
		try {
			persist(target, ChunkPos.containing(copy.blockPosition()), data, receipt);
			write(file, receipt);
			remember(source, data);
			awaitingRider.remove(key);
		} catch (IOException error) {
			throw new UncheckedIOException(error);
		}
	}

	private static void removeTree(Entity root) {
		var all = new ArrayList<Entity>();
		root.getIndirectPassengers().forEach(all::add);
		// Discarding destroys container vehicles and spills a second copy of their saved cargo.
		for (var passenger : all) if (!(passenger instanceof ServerPlayer)) passenger.remove(Entity.RemovalReason.CHANGED_DIMENSION);
		root.remove(Entity.RemovalReason.CHANGED_DIMENSION);
	}

	/** Scan occupied entity sectors only; at most one archived chunk is imported per server tick. */
	void tick(List<ServerLevel> retiredLevels) {
		for (var level : retiredLevels) {
			if (!scanned.add(level.dimension())) continue;
			String body = SolarWorld.terrainBody(level);
			if (body != null) for (var pos : chunks(entityDirectory(level))) pending.add(new Chunk(body, level.dimension(), pos));
		}
		Chunk chunk = pending.poll();
		if (chunk == null) return;
		var level = server.getLevel(chunk.dimension);
		try (var regions = regions(level)) {
			var data = regions.read(chunk.pos);
			if (data == null) return;
			for (var tag : data.getListOrEmpty("Entities")) if (tag instanceof CompoundTag saved) {
				var id = saved.read("UUID", net.minecraft.core.UUIDUtil.CODEC).orElseThrow();
				if (completed.contains(chunk.body + "/" + id)) continue;
				Entity entity = level.getEntity(id);
				if (entity == null) entity = load(saved, level);
				if (entity == null) throw new IllegalStateException("Cannot load archived entity " + id);
				migrate(entity);
			}
		} catch (IOException e) { throw new UncheckedIOException(e); }
	}

	private Path entityDirectory(ServerLevel level) {
		return ((MinecraftServerAccessor) server).vanadium$storage().getDimensionPath(level.dimension()).resolve("entities");
	}

	private RegionFileStorage regions(ServerLevel level) {
		return new RegionFileStorage(new RegionStorageInfo(server.getWorldData().getLevelName(), level.dimension(), "entities"),
			entityDirectory(level), false);
	}

	@FunctionalInterface
	interface Persistence { boolean persisted() throws IOException; }

	/**
	 * A transfer may be acknowledged only after the destination's own record is on disk. A save call that returns
	 * normally is not proof: vanilla logs and continues after a chunk write failure, so the receipt has to stay
	 * recoverable until its entity can actually be read back from the destination container.
	 */
	static void saveAndAcknowledge(CompoundTag receipt, Runnable save, Persistence persistence) throws IOException {
		save.run();
		if (!persistence.persisted()) throw new IOException("Destination entity tree was not saved; transfer remains pending");
		receipt.putBoolean("done", true);
	}

	private void persist(ServerLevel level, ChunkPos pos, CompoundTag data, CompoundTag receipt) throws IOException {
		var id = data.read("UUID", UUIDUtil.CODEC).orElseThrow();
		Runnable save = () -> server.saveEverything(false, true, true);
		Persistence probe = () -> {
			if (!receipt.contains("rider")) return data.equals(record(level, pos, id));
			var saved = playerData(receipt.read("rider", UUIDUtil.CODEC).orElseThrow());
			var vehicle = saved.getCompoundOrEmpty("RootVehicle");
			return saved.read("Dimension", Level.RESOURCE_KEY_CODEC).filter(level.dimension()::equals).isPresent()
				&& vehicle.read("Attach", UUIDUtil.CODEC).equals(receipt.read("mount", UUIDUtil.CODEC))
				&& data.equals(vehicle.getCompoundOrEmpty("Entity"));
		};
		try {
			saveAndAcknowledge(receipt, save, probe);
		} catch (IOException | CompletionException first) {
			// A transient writer failure need not stop the server. Neither attempt yields to gameplay.
			try { saveAndAcknowledge(receipt, save, probe); }
			catch (IOException | CompletionException second) {
				throw new IOException("Cannot persist transferred entity " + id + " in " + level.dimension().identifier()
					+ " at " + pos + "; receipt remains pending", second);
			}
		}
	}

	private boolean locatePlayedEntity(UUID id, ServerLevel target, ChunkPos expected) throws IOException {
		if (!SolarWorld.retired(target) && record(target, expected, id) != null) return true;
		for (var level : server.getAllLevels()) {
			if (SolarWorld.retired(level)) continue;
			try (var regions = regions(level)) {
				for (var pos : chunks(entityDirectory(level)))
					if (find(regions.read(pos), "Entities", id) != null) return true;
			}
		}
		return false;
	}

	private CompoundTag record(ServerLevel level, ChunkPos pos, UUID id) throws IOException {
		try (var regions = regions(level)) { return find(regions.read(pos), "Entities", id); }
	}

	private static CompoundTag find(CompoundTag parent, String field, UUID id) {
		if (parent != null) for (var tag : parent.getListOrEmpty(field)) if (tag instanceof CompoundTag entity) {
			if (entity.read("UUID", UUIDUtil.CODEC).filter(id::equals).isPresent()) return entity;
			var passenger = find(entity, "Passengers", id);
			if (passenger != null) return passenger;
		}
		return null;
	}

	static boolean containsTree(CompoundTag record, CompoundTag expected) {
		var id = expected.read("UUID", UUIDUtil.CODEC).orElseThrow();
		if (record == null || record.read("UUID", UUIDUtil.CODEC).filter(id::equals).isEmpty()) return false;
		for (var tag : expected.getListOrEmpty("Passengers")) if (tag instanceof CompoundTag child) {
			if (record.getListOrEmpty("Passengers").stream().noneMatch(saved ->
				saved instanceof CompoundTag passenger && containsTree(passenger, child))) return false;
		}
		return true;
	}

	private static List<ChunkPos> chunks(Path directory) {
		var result = new ArrayList<ChunkPos>();
		if (Files.notExists(directory)) return result;
		try (var files = Files.list(directory)) {
			for (var path : files.sorted().toList()) {
				var match = java.util.regex.Pattern.compile("r\\.(-?\\d+)\\.(-?\\d+)\\.mca").matcher(path.getFileName().toString());
				if (!match.matches()) continue;
				int rx = Integer.parseInt(match.group(1)), rz = Integer.parseInt(match.group(2));
				try (var header = new RandomAccessFile(path.toFile(), "r")) {
					for (int n = 0; n < 1024 && header.getFilePointer() + 4 <= header.length(); n++)
						if (header.readInt() != 0) result.add(new ChunkPos(rx * 32 + (n & 31), rz * 32 + (n >> 5)));
				}
			}
		} catch (IOException e) { throw new UncheckedIOException(e); }
		return result;
	}

	private void write(Path file, CompoundTag data) {
		try {
			// NbtIo writes the complete staging file; DurableFiles forces it and then the receipt's directory entry.
			DurableFiles.publish(server.getWorldPath(LevelResource.ROOT), file, staging -> NbtIo.writeCompressed(data, staging));
		} catch (IOException e) { throw new UncheckedIOException(e); }
	}
}
