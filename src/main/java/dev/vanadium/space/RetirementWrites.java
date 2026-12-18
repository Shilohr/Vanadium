package dev.vanadium.space;

import dev.vanadium.migration.DurableFiles;
import dev.vanadium.space.simulation.ImpactEvent;
import dev.vanadium.terrain.TerrainStorage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Supplier;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.storage.LevelResource;

/** The region images vanilla actually submitted, including failures that preceded the retirement flush. */
public final class RetirementWrites {
	public interface Access { RetirementWrites vanadium$retirementWrites(); }
	private record Write(Supplier<CompoundTag> image, CompletableFuture<Void> result) {}
	private final Map<ChunkPos, Write> writes = new HashMap<>();
	private boolean retiring;

	public synchronized void submitted(ChunkPos pos, Supplier<CompoundTag> image, CompletableFuture<Void> write) {
		var submitted = new Write(image, write);
		writes.put(pos, submitted);
		write.thenRun(() -> {
			synchronized (this) {
				if (!retiring) writes.remove(pos, submitted);
			}
		});
	}

	public synchronized void serializationFailed(ChunkPos pos, Supplier<CompoundTag> image) {
		writes.put(pos, new Write(image, null));
	}

	private synchronized void begin() { retiring = true; }

	private synchronized boolean reported(CompletionException failure) {
		for (var write : writes.values()) {
			var result = write.result();
			if (result != null && result.isCompletedExceptionally() && cause(result.exceptionNow()) == cause(failure)) return true;
		}
		return false;
	}

	private static Throwable cause(Throwable failure) {
		while (failure instanceof CompletionException && failure.getCause() != null) failure = failure.getCause();
		return failure;
	}

	static void flush(MinecraftServer server, List<ImpactEvent> impacts) throws IOException {
		var sources = new LinkedHashMap<ServerLevel, Path>();
		Path root = server.getWorldPath(LevelResource.ROOT);
		for (var event : impacts) if (!event.keepsTerrain()) for (var body : event.sources()) {
			var level = server.getLevel(SolarWorld.dimension(body.id()));
			if (!body.definition.landable() || level == null) continue;
			sources.put(level, root.resolve("vanadium/terrain-repair").resolve(body.id()));
			for (var bank : TerrainStorage.of(server).pageContainers("body/" + body.id())) {
				var page = server.getLevel(bank);
				if (page == null) throw new IOException("Missing retiring terrain container: " + bank);
				sources.put(page, root.resolve("vanadium/terrain-repair-pages").resolve(bank.identifier().getNamespace())
					.resolve(bank.identifier().getPath()));
			}
		}
		if (sources.isEmpty()) return;
		for (var level : sources.keySet()) of(level).begin();
		try {
			server.saveEverything(false, true, true);
		} catch (CompletionException first) {
			// Preserve outstanding source images even if the flush did not reach all levels.
			for (var entry : sources.entrySet()) of(entry.getKey()).stage(entry.getKey(), entry.getValue());
			if (sources.keySet().stream().noneMatch(level -> of(level).reported(first))) throw first;
			server.saveEverything(false, true, true);
		}
		// Stage *all* bodies before retrying a failing region on any one of them.
		for (var entry : sources.entrySet()) of(entry.getKey()).stage(entry.getKey(), entry.getValue());
		for (var entry : sources.entrySet()) of(entry.getKey()).finish(entry.getKey(), entry.getValue());
	}

	private static RetirementWrites of(ServerLevel level) {
		return ((Access) level.getChunkSource().chunkMap).vanadium$retirementWrites();
	}

	/** Do not hold this lock while waiting on the IO worker, whose completion callbacks use it too. */
	private void stage(ServerLevel level, Path directory) throws IOException {
		var store = level.getChunkSource().chunkMap;
		Path root = level.getServer().getWorldPath(LevelResource.ROOT);
		Map<ChunkPos, Write> submitted;
		synchronized (this) { submitted = Map.copyOf(writes); }
		for (var entry : submitted.entrySet()) {
			CompoundTag expected = entry.getValue().image().get();
			var pos = entry.getKey();
			Path file = directory.resolve(pos.x() + "." + pos.z() + ".nbt");
			try {
				// If a previous flush staged a repair, replace it with the newest image even if vanilla retried.
				if (Files.notExists(file) && store.read(pos).join().filter(expected::equals).isPresent()) continue;
			} catch (CompletionException unreadable) { /* Keep the live image for recovery. */ }
			DurableFiles.publish(root, file, staging -> NbtIo.writeCompressed(expected, staging));
		}
	}

	private void finish(ServerLevel level, Path directory) throws IOException {
		var store = level.getChunkSource().chunkMap;
		Path root = level.getServer().getWorldPath(LevelResource.ROOT);
		Path region = DimensionType.getStorageFolder(level.dimension(), root).resolve("region");
		if (!Files.notExists(directory)) try (var entries = Files.list(directory)) {
			for (Path file : entries.filter(p -> p.getFileName().toString().endsWith(".nbt")).toList()) {
				var expected = NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap());
				var pos = position(file, expected);
				store.write(pos, expected).join();
				store.synchronize(true).join();
				if (store.read(pos).join().filter(expected::equals).isEmpty())
					throw new IOException("Retiring chunk still differs from its last save: " + file);
				DurableFiles.forceAncestors(root, region);
				clear(file);
			}
		}
		if (!Files.notExists(region)) DurableFiles.forceAncestors(root, region);
		synchronized (this) { writes.clear(); retiring = false; }
	}

	private static void clear(Path file) throws IOException {
		Files.delete(file);
		DurableFiles.forceDirectory(file.getParent());
	}

	private static ChunkPos position(Path file, CompoundTag tag) throws IOException {
		var pos = new ChunkPos(tag.getInt("xPos").orElseThrow(), tag.getInt("zPos").orElseThrow());
		if (!file.getFileName().toString().equals(pos.x() + "." + pos.z() + ".nbt"))
			throw new IOException("Mismatched chunk repair: " + file);
		return pos;
	}

	/** Replay an interrupted exceptional write under the save lock, before vanilla opens any region or admits players. */
	public static void recover(Path root) throws IOException {
		Path repairs = root.resolve("vanadium/terrain-repair");
		if (!Files.notExists(repairs)) try (var bodies = Files.list(repairs)) {
			for (Path body : bodies.filter(Files::isDirectory).toList()) {
				recover(root, body, SolarWorld.dimension(body.getFileName().toString()));
			}
		}
		Path pages = root.resolve("vanadium/terrain-repair-pages");
		if (Files.notExists(pages)) return;
		var storage = new TerrainStorage(root);
		try (var files = Files.walk(pages)) {
			for (var directory : files.filter(p -> p.getFileName().toString().endsWith(".nbt")).map(Path::getParent).distinct().toList()) {
				var id = pages.relativize(directory);
				if (id.getNameCount() < 2) throw new IOException("Invalid page repair directory: " + directory);
				var key = ResourceKey.create(Registries.DIMENSION, Identifier.fromNamespaceAndPath(
					id.getName(0).toString(), id.subpath(1, id.getNameCount()).toString().replace('\\', '/')));
				var resolver = storage.bindings(key);
				if (resolver == null || !resolver.hasPages()) throw new IOException("Unpublished page repair: " + key);
				recover(root, directory, key);
			}
		}
	}

	private static void recover(Path root, Path directory, ResourceKey<Level> key) throws IOException {
		Path region = DimensionType.getStorageFolder(key, root).resolve("region");
		var info = new RegionStorageInfo(root.getFileName().toString(), key, "chunk");
		try (var files = Files.list(directory); var store = new RegionFileStorage(info, region, false)) {
			for (Path file : files.filter(p -> p.getFileName().toString().endsWith(".nbt")).toList()) {
				var expected = NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap());
				var pos = position(file, expected);
				store.write(pos, expected);
				store.flush();
				if (!expected.equals(store.read(pos))) throw new IOException("Chunk repair did not persist: " + file);
				DurableFiles.forceAncestors(root, region);
				clear(file);
			}
		}
	}
}
