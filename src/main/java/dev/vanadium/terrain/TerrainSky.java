package dev.vanadium.terrain;

import dev.vanadium.mixin.tracking.ChunkMapAccessor;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.GlobalPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ImposterProtoChunk;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.lighting.ChunkSkyLightSources;
import org.jspecify.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/** Face-oriented direct sky, shared by all the vanilla light engines of a saved lattice. */
public final class TerrainSky {
	private record Ray(TerrainResolver bindings, TerrainFace face, long u, long v) {
		Intervals intervals() {
			var bands = bindings.skyBands(face, u, v);
			var extent = bindings.generation();
			return new Intervals(bands, extent == null ? -1 : extent.highestUnbound(face, u, v, bands));
		}
	}
	private record Intervals(List<TerrainResolver.Band> bands, long highestUnknown) {}
	private record Disk(TerrainResolver bindings, TerrainProjection.Read read) {}
	private static final int COLD_LIMIT = 512;
	private final LinkedHashMap<Disk, CompletableFuture<Optional<TerrainSkyData>>> disk = new LinkedHashMap<>(64, .75f, true);
	// Main thread. Authoritative writes precede background reconciliation of newly available intervals.
	private final Set<Ray> edited = new LinkedHashSet<>();
	private final Set<Ray> available = new LinkedHashSet<>();

	static TerrainResolver.@Nullable Frame frame(TerrainResolver bindings, ServerLevel level, int x, int z) {
		var frame = bindings.pageFrameAt(level.dimension(), x, z);
		if (frame != null || bindings.legacy() == null || level.dimension() != bindings.legacy().container().dimension()) return frame;
		var pos = new BlockPos(x, 0, z);
		int region = bindings.legacy().layout().regionAt(pos);
		if (region < 0 || region >= TerrainFace.values().length) return null;
		frame = bindings.frameAt(GlobalPos.of(level.dimension(), pos));
		var coords = frame.coordinates();
		return bindings.hasPageStack(coords.face(), coords.face().fromLocal(coords.local(pos))) ? frame : null;
	}

	static boolean applies(TerrainResolver bindings, ServerLevel level, ChunkPos pos) {
		return bindings.hasPages() && (frame(bindings, level, pos.getMinBlockX(), pos.getMinBlockZ()) != null
			|| frame(bindings, level, pos.getMaxBlockX(), pos.getMinBlockZ()) != null
			|| frame(bindings, level, pos.getMinBlockX(), pos.getMaxBlockZ()) != null
			|| frame(bindings, level, pos.getMaxBlockX(), pos.getMaxBlockZ()) != null);
	}

	private static Ray ray(TerrainResolver bindings, TerrainFrame coords, int x, int z) {
		var local = coords.face().fromLocal(coords.local(new BlockPos(x, coords.origin().getY(), z)));
		return new Ray(bindings, coords.face(), local.x(), local.z());
	}

	/** The light worker keeps this wrapper only while using this particular chunk and immutable layout. */
	public static final class Columns extends ChunkSkyLightSources {
		private record Column(TerrainResolver.Frame frame, Intervals intervals) {}
		private final Column[] columns = new Column[256];
		private final ServerLevel level;
		private final TerrainSky sky;
		public final TerrainResolver bindings;
		public final ChunkSkyLightSources vanilla;

		public Columns(ServerLevel level, TerrainResolver bindings, ChunkPos pos, ChunkSkyLightSources vanilla) {
			super(level);
			this.level = level;
			this.bindings = bindings;
			this.vanilla = vanilla;
			this.sky = TerrainStorage.of(level.getServer()).sky;
			for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
				int wx = pos.getMinBlockX() + x, wz = pos.getMinBlockZ() + z;
				var frame = frame(bindings, level, wx, wz);
				if (frame != null) columns[x + z * 16] = new Column(frame, ray(bindings, frame.coordinates(), wx, wz).intervals());
			}
		}

		@Override public int getLowestSourceY(int x, int z) {
			var column = columns[x + 16 * z];
			return column == null ? vanilla.getLowestSourceY(x, z) : sky.cutoff(level.getServer(), bindings, column.frame, column.intervals);
		}

		@Override public int getHighestLowestSourceY() {
			int result = NEGATIVE_INFINITY;
			for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) result = Math.max(result, getLowestSourceY(x, z));
			return result;
		}
	}

	public static boolean hasColumns(ServerLevel level, TerrainResolver bindings, int x, int z) {
		return applies(bindings, level, new ChunkPos(x, z));
	}

	private int cutoff(MinecraftServer server, TerrainResolver bindings, TerrainResolver.Frame view, Intervals intervals) {
		var bands = intervals.bands;
		var above = Blocks.AIR.defaultBlockState();
		long aboveBottom = 0;
		for (int i = bands.size() - 1; i >= 0; i--) {
			var band = bands.get(i);
			long top = band.top();
			if (i + 1 < bands.size() && top != aboveBottom - 1) {
				if (bindings.generation() == null || TerrainSkyData.blocked(above, Blocks.AIR.defaultBlockState()))
					return storageHeight(view, aboveBottom, false);
				above = Blocks.AIR.defaultBlockState();
			}
			if (intervals.highestUnknown > top) return storageHeight(view, intervals.highestUnknown, true);
			var sample = sample(server, bindings, band);
			if (sample == null || TerrainSkyData.blocked(above, sample.top())) return storageHeight(view, top, true);
			if (sample.lowestSource() != TerrainSkyData.CLEAR)
				return storageHeight(view, Math.addExact(band.bottom(), sample.lowestSource() - band.minY()), false);
			above = sample.bottom();
			aboveBottom = band.bottom();
		}
		if (intervals.highestUnknown >= 0) return storageHeight(view, intervals.highestUnknown, true);
		return bands.isEmpty() && bindings.generation() == null ? view.container().maxY() + 1 : ChunkSkyLightSources.NEGATIVE_INFINITY;
	}

	private static int storageHeight(TerrainResolver.Frame view, long height, boolean above) {
		var frame = view.coordinates();
		long anchor = frame.face().fromLocal(frame.anchor()).y();
		int y = frame.origin().getY();
		// Only the container range is meaningful to vanilla's section loops.
		if (height > anchor && height - anchor < 0 || height > anchor && height - anchor > view.container().maxY() - y)
			return view.container().maxY() + 1;
		if (height < anchor && anchor - height < 0 || height < anchor && anchor - height > y - view.container().minY() + 1L)
			return ChunkSkyLightSources.NEGATIVE_INFINITY;
		return (int) (height - anchor + y + (above ? 1 : 0));
	}

	private TerrainSkyData.@Nullable Sample sample(MinecraftServer server, TerrainResolver bindings, TerrainResolver.Band band) {
		var level = server.getLevel(band.frame().container().dimension());
		if (level == null) return null;
		var source = level.getChunkSource();
		var chunk = source.getChunkForLighting(band.x() >> 4, band.z() >> 4);
		if (chunk instanceof ImposterProtoChunk wrapper) chunk = wrapper.getWrapped();
		if (chunk instanceof ChunkAccess resident)
			return ((TerrainSkyData.Cached) resident).vanadium$columnSamples().resident(resident, band);
		var key = new Disk(bindings, new TerrainProjection.Read(level.dimension(), new ChunkPos(band.x() >> 4, band.z() >> 4)));
		CompletableFuture<Optional<TerrainSkyData>> pending;
		synchronized (disk) {
			pending = disk.get(key);
			if (pending == null) {
				if (disk.size() >= COLD_LIMIT) {
					var oldest = disk.entrySet().iterator();
					while (oldest.hasNext()) if (oldest.next().getValue().isDone()) { oldest.remove(); break; }
					if (disk.size() >= COLD_LIMIT) return null;
				}
				pending = ((ChunkMapAccessor) source.chunkMap).vanadium$readChunk(key.read.chunk())
					.thenApply(tag -> tag.map(nbt -> TerrainSkyData.read(level, bindings, key.read.chunk(), nbt)));
				disk.put(key, pending);
				pending.thenAccept(image -> {
					if (image.isPresent()) server.execute(() -> markChunk(level, bindings, key.read.chunk()));
				});
			}
		}
		return pending.getNow(Optional.empty()).map(data -> data.saved(band)).orElse(null);
	}

	public static void changed(LevelChunk chunk, BlockPos pos) {
		if (!(chunk.getLevel() instanceof ServerLevel level)) return;
		var bindings = TerrainBlockAccess.bindings(level);
		if (bindings == null || !bindings.hasPages()) return;
		var frame = frame(bindings, level, pos.getX(), pos.getZ());
		if (frame == null || bindings.owner(frame.coordinates().local(pos)) != frame) return;
		((TerrainSkyData.Cached) chunk).vanadium$columnSamples().changed(pos);
		TerrainStorage.of(level.getServer()).sky.edited.add(ray(bindings, frame.coordinates(), pos.getX(), pos.getZ()));
	}

	public static void loaded(ServerLevel level, LevelChunk chunk) {
		var bindings = TerrainBlockAccess.bindings(level);
		if (bindings == null || !applies(bindings, level, chunk.getPos())) return;
		var sky = TerrainStorage.of(level.getServer()).sky;
		synchronized (sky.disk) { sky.disk.remove(new Disk(bindings, new TerrainProjection.Read(level.dimension(), chunk.getPos()))); }
		sky.markChunk(level, bindings, chunk.getPos());
	}

	private void markChunk(ServerLevel level, TerrainResolver bindings, ChunkPos pos) {
		if (bindings != TerrainBlockAccess.bindings(level)) return;
		for (int x = pos.getMinBlockX(); x <= pos.getMaxBlockX(); x++) for (int z = pos.getMinBlockZ(); z <= pos.getMaxBlockZ(); z++) {
			var frame = frame(bindings, level, x, z);
			if (frame != null) available.add(ray(bindings, frame.coordinates(), x, z));
		}
	}

	public static void reconcile(MinecraftServer server) {
		var store = TerrainStorage.of(server);
		if (store == null) return;
		var sky = store.sky;
		for (int i = 0; i < 512 && !(sky.edited.isEmpty() && sky.available.isEmpty()); i++) {
			boolean edit = !sky.edited.isEmpty();
			var it = (edit ? sky.edited : sky.available).iterator();
			var ray = it.next();
			it.remove();
			if (edit) sky.available.remove(ray);
			var intervals = ray.intervals();
			for (var band : intervals.bands) {
				var level = server.getLevel(band.frame().container().dimension());
				if (level == null || TerrainBlockAccess.bindings(level) != ray.bindings) continue;
				var chunk = level.getChunkSource().getChunkNow(band.x() >> 4, band.z() >> 4);
				if (chunk == null) continue;
				var engine = level.getLightEngine();
				int threshold = sky.cutoff(server, ray.bindings, band.frame(), intervals);
				var listener = engine.getLayerListener(LightLayer.SKY);
				var pos = new BlockPos.MutableBlockPos();
				for (int y = band.minY(); y <= band.maxY(); y++) {
					pos.set(band.x(), y, band.z());
					if (edit || y == band.minY() || y == band.maxY() || (listener.getLightValue(pos) == 15) != (y >= threshold))
						engine.checkBlock(pos.immutable());
				}
			}
		}
	}
}
