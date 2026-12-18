package dev.vanadium.client;

import dev.vanadium.terrain.TerrainLightView;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.network.protocol.game.ClientboundLevelChunkPacketData;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.DataLayer;
import org.jspecify.annotations.Nullable;

import java.util.Map;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Render workers see complete columns. None of the projected block entities registers another ticker. */
public final class TerrainColumns {
	public interface Holder { TerrainColumns vanadium$columns(); }

	private record Lights(DataLayer sky, DataLayer block) {}
	private record Column(LevelChunk chunk, Map<Integer, Lights> light) {}
	private final Map<Long, Column> columns = new ConcurrentHashMap<>();

	public @Nullable LevelChunk get(int x, int z) {
		var column = columns.get(ChunkPos.pack(x, z));
		return column == null ? null : column.chunk;
	}

	public @Nullable DataLayer light(int x, int y, int z, LightLayer layer) {
		var column = columns.get(ChunkPos.pack(x, z));
		var section = column == null ? null : column.light.get(y);
		return section == null ? null : layer == LightLayer.SKY ? section.sky : section.block;
	}

	public boolean put(ClientLevel level, ChunkPos pos, Optional<ClientboundLevelChunkPacketData> data, List<TerrainLightView> updates) {
		LevelChunk chunk;
		if (data.isPresent()) {
			chunk = new LevelChunk(level, pos) {
				@Override public void addAndRegisterBlockEntity(BlockEntity entity) { setBlockEntity(entity); }
			};
			chunk.replaceWithPacketData(pos.x(), pos.z(), data.get());
		} else {
			chunk = get(pos.x(), pos.z());
			if (chunk == null) return false;
		}
		var layers = new HashMap<Integer, Lights>();
		for (var entry : updates) {
			if (entry.sectionY() < level.getMinSectionY() || entry.sectionY() > level.getMaxSectionY())
				throw new IllegalArgumentException("Terrain light outside build height");
			layers.put(entry.sectionY(), new Lights(TerrainLightView.unpack(entry.sky()), TerrainLightView.unpack(entry.block())));
		}
		columns.put(pos.pack(), new Column(chunk, Map.copyOf(layers)));
		remesh(level, pos);
		return true;
	}

	public void retain(ClientLevel level, Set<Long> retained) {
		for (var it = columns.entrySet().iterator(); it.hasNext();) {
			var entry = it.next();
			if (!retained.contains(entry.getKey())) {
				it.remove();
				remesh(level, entry.getValue().chunk.getPos());
			}
		}
	}

	private static void remesh(ClientLevel level, ChunkPos pos) {
		level.setSectionRangeDirty(pos.x() - 1, level.getMinSectionY(), pos.z() - 1,
			pos.x() + 1, level.getMaxSectionY(), pos.z() + 1);
	}
}
