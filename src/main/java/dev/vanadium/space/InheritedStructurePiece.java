package dev.vanadium.space;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceType;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** The surviving volume of an already placed piece. Its generator payload belongs to the original frame. */
public final class InheritedStructurePiece extends StructurePiece {
	static final int REFERENCE_REACH = 8; // Vanilla discards more distant chunk references on load.
	public static final StructurePieceType TYPE = (context, tag) -> new InheritedStructurePiece(tag);
	private final CompoundTag origin;

	InheritedStructurePiece(BoundingBox bounds, CompoundTag origin) {
		super(TYPE, 0, bounds);
		this.origin = origin;
	}

	private InheritedStructurePiece(CompoundTag tag) {
		super(TYPE, tag);
		origin = tag.getCompound("vanadium:origin").orElseThrow();
	}

	public static CompoundTag origin(String body, ChunkPos anchor, int index, CompoundTag piece) {
		if (piece.getStringOr("id", "").equals("vanadium_worlds:inherited_piece"))
			return piece.getCompound("vanadium:origin").orElseThrow();
		var origin = new CompoundTag();
		origin.putString("body", body);
		origin.putLong("start", anchor.pack());
		origin.putInt("index", index);
		origin.put("piece", piece);
		return origin;
	}

	/** Add to anchors in a single destination chart. Every referenced chunk must be able to reach its anchor. */
	public static void addFragment(Map<ChunkPos, List<StructurePiece>> groups, BoundingBox box, CompoundTag origin) {
		var min = ChunkPos.containing(StructureVolumes.min(box));
		var max = ChunkPos.containing(StructureVolumes.max(box));
		for (var entry : groups.entrySet()) {
			if (entry.getKey().getChessboardDistance(min) <= REFERENCE_REACH && entry.getKey().getChessboardDistance(max) <= REFERENCE_REACH) {
				entry.getValue().add(new InheritedStructurePiece(box, origin));
				return;
			}
		}
		var center = ChunkPos.containing(box.getCenter());
		if (center.getChessboardDistance(min) <= REFERENCE_REACH && center.getChessboardDistance(max) <= REFERENCE_REACH) {
			groups.computeIfAbsent(center, unused -> new ArrayList<>()).add(new InheritedStructurePiece(box, origin));
			return;
		}
		for (int x = min.x(); x <= max.x(); x += REFERENCE_REACH) for (int z = min.z(); z <= max.z(); z += REFERENCE_REACH) {
			var region = new BoundingBox(x*16, box.minY(), z*16, (x+REFERENCE_REACH)*16-1, box.maxY(), (z+REFERENCE_REACH)*16-1);
			addFragment(groups, StructureVolumes.intersection(box, region), origin);
		}
	}

	@Override protected void addAdditionalSaveData(StructurePieceSerializationContext context, CompoundTag tag) {
		tag.put("vanadium:origin", origin);
	}

	@Override public void postProcess(WorldGenLevel level, StructureManager structures, ChunkGenerator generator,
			RandomSource random, BoundingBox writable, ChunkPos chunk, BlockPos reference) {
		// Remeshing copies the actual terrain, including edits, consumed loot and excavations.
	}
}
