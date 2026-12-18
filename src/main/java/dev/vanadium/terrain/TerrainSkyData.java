package dev.vanadium.terrain;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.storage.SerializableChunkData;
import net.minecraft.world.level.lighting.LightEngine;
import net.minecraft.world.phys.shapes.Shapes;
import org.jspecify.annotations.Nullable;

import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

/** A column's two end states and first obstructed interior edge. Stored with the palettes they describe. */
public final class TerrainSkyData {
	private static final String TAG = "vanadium:sky_columns";
	static final int CLEAR = Integer.MIN_VALUE;
	private static final BlockState AIR = Blocks.AIR.defaultBlockState();
	record Sample(BlockState top, BlockState bottom, int lowestSource) {}
	private record Range(int column, int low, int high) {
		Range(TerrainResolver.Band b) { this((b.x() & 15) + 16 * (b.z() & 15), b.minY(), b.maxY()); }
	}
	private final Map<Range, Sample> samples = new HashMap<>();

	public interface Cached { TerrainSkyData vanadium$columnSamples(); }
	public interface Saved { void vanadium$captureSky(TerrainSkyData sky); }

	synchronized Sample resident(ChunkAccess chunk, TerrainResolver.Band band) {
		var range = new Range(band);
		return samples.computeIfAbsent(range, r -> inspect(chunk.getSections(), chunk.getMinSectionY(), r));
	}

	public synchronized void changed(BlockPos pos) {
		int column = (pos.getX() & 15) + 16 * (pos.getZ() & 15);
		samples.keySet().removeIf(r -> r.column == column && pos.getY() >= r.low && pos.getY() <= r.high);
	}

	@Nullable Sample saved(TerrainResolver.Band band) { return samples.get(new Range(band)); }

	static boolean blocked(BlockState upper, BlockState lower) {
		return lower.getLightDampening() != 0 || Shapes.faceShapeOccludes(LightEngine.getOcclusionShape(upper, Direction.DOWN),
			LightEngine.getOcclusionShape(lower, Direction.UP));
	}

	private static Sample inspect(LevelChunkSection[] sections, int minSection, Range range) {
		int x = range.column & 15, z = range.column >> 4;
		var top = state(sections, minSection, x, range.high, z);
		var bottom = state(sections, minSection, x, range.low, z);
		var above = top;
		for (int y = range.high - 1; y >= range.low; y--) {
			var section = sections[(y >> 4) - minSection];
			if (section == null || section.hasOnlyAir()) {
				if (blocked(above, AIR)) return new Sample(top, bottom, y + 1);
				above = AIR;
				y &= ~15;
			} else {
				var below = section.getBlockState(x, y & 15, z);
				if (blocked(above, below)) return new Sample(top, bottom, y + 1);
				above = below;
			}
		}
		return new Sample(top, bottom, CLEAR);
	}

	private static BlockState state(LevelChunkSection[] sections, int minSection, int x, int y, int z) {
		var section = sections[(y >> 4) - minSection];
		return section == null ? AIR : section.getBlockState(x, y & 15, z);
	}

	/** The snapshot already holds independent section copies. Never read a live chunk on the I/O worker. */
	public static @Nullable TerrainSkyData capture(ServerLevel level, TerrainResolver bindings, SerializableChunkData data) {
		var pos = data.chunkPos();
		if (!TerrainSky.applies(bindings, level, pos)) return null;
		var sections = new LevelChunkSection[level.getSectionsCount()];
		for (var entry : data.sectionData()) if (entry.chunkSection() != null)
			sections[entry.y() - level.getMinSectionY()] = entry.chunkSection();
		var image = new TerrainSkyData();
		for (int x = pos.getMinBlockX(); x <= pos.getMaxBlockX(); x++) for (int z = pos.getMinBlockZ(); z <= pos.getMaxBlockZ(); z++) {
			var frame = TerrainSky.frame(bindings, level, x, z);
			if (frame == null) continue;
			var coords = frame.coordinates();
			var p = coords.face().fromLocal(coords.local(new BlockPos(x, coords.origin().getY(), z)));
			for (var band : bindings.skyBands(coords.face(), p.x(), p.z())) if (band.frame() == frame) {
				var range = new Range(band);
				image.samples.put(range, inspect(sections, level.getMinSectionY(), range));
			}
		}
		return image;
	}

	public void writeTo(CompoundTag chunk) {
		var table = new CompoundTag();
		var palette = new LinkedHashMap<BlockState, Integer>();
		int[] rows = new int[samples.size() * 6];
		int i = 0;
		for (var entry : samples.entrySet()) {
			var range = entry.getKey();
			var sample = entry.getValue();
			rows[i++] = range.column; rows[i++] = range.low; rows[i++] = range.high;
			rows[i++] = sample.lowestSource;
			rows[i++] = palette.computeIfAbsent(sample.top, unused -> palette.size());
			rows[i++] = palette.computeIfAbsent(sample.bottom, unused -> palette.size());
		}
		table.putInt("version", 1);
		table.putString("content_sha256", contentRevision(chunk));
		table.store("states", BlockState.CODEC.listOf(), new ArrayList<>(palette.keySet()));
		table.putIntArray("intervals", rows);
		chunk.put(TAG, table);
	}

	static @Nullable TerrainSkyData read(ServerLevel level, TerrainResolver bindings, ChunkPos pos, CompoundTag chunk) {
		if (chunk.getIntOr("xPos", Integer.MIN_VALUE) != pos.x() || chunk.getIntOr("zPos", Integer.MIN_VALUE) != pos.z()
			|| !chunk.getStringOr("Status", "").equals("minecraft:full")) return null;
		var table = chunk.getCompoundOrEmpty(TAG);
		if (table.getIntOr("version", -1) == 1 && table.getStringOr("content_sha256", "").equals(contentRevision(chunk))) {
			var palette = table.read("states", BlockState.CODEC.listOf());
			var rows = table.getIntArray("intervals");
			if (palette.isPresent() && rows.isPresent()) {
				var image = new TerrainSkyData();
				var states = palette.get();
				var data = rows.get();
				if (data.length % 6 == 0 && data.length <= 256 * 3 * 6) {
					for (int i = 0; i < data.length; i += 6) {
						int a = data[i + 4], b = data[i + 5];
						if (a < 0 || a >= states.size() || b < 0 || b >= states.size()) return null;
						image.samples.put(new Range(data[i], data[i + 1], data[i + 2]), new Sample(states.get(a), states.get(b), data[i + 3]));
					}
					return image;
				}
			}
		}
		// Old chunk or a palette edited without its summary: derive knowledge from the actual saved image.
		var snapshot = SerializableChunkData.parse(level, level.palettedContainerFactory(), chunk);
		return snapshot == null ? null : capture(level, bindings, snapshot);
	}

	private static String contentRevision(CompoundTag chunk) {
		try {
			var digest = MessageDigest.getInstance("SHA-256");
			try (var out = new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(), digest))) {
				for (var entry : chunk.getListOrEmpty("sections")) {
					var section = entry.asCompound().orElseThrow();
					var blocks = section.getCompound("block_states");
					if (blocks.isPresent()) {
						out.writeInt(section.getByteOr("Y", (byte) 0));
						NbtIo.write(blocks.get(), out);
					}
				}
			}
			return HexFormat.of().formatHex(digest.digest());
		} catch (NoSuchAlgorithmException | IOException impossible) { throw new IllegalStateException(impossible); }
	}
}
