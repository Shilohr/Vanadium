package dev.vanadium.space;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import dev.vanadium.terrain.TerrainAddress.Cell;
import dev.vanadium.terrain.TerrainFrame;
import dev.vanadium.terrain.TerrainResolver;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.nbt.visitors.CollectFields;
import net.minecraft.nbt.visitors.FieldSelector;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;
import net.minecraft.world.phys.Vec3;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/**
 * Builds real starts at STRUCTURE_STARTS, so the normal reference step and StructureManager can find them
 * even before the anchor has terrain. Frozen start metadata wins over a seed; a missing original start
 * is computed by its own generator without requesting a FULL chunk or running decoration.
 */
final class InheritedStructures {
	private static final int REACH = InheritedStructurePiece.REFERENCE_REACH;
	private static final String VERSION_TAG = "vanadium:inherited_structures";
	private static final int VERSION = 2;
	private record Column(String body, ChunkPos pos) {}
	private record Projection(String target, Column source) {}
	record Saved(CompoundTag data, boolean hasReferences) {
		CompoundTag starts() { return data.getCompoundOrEmpty("starts"); }
		CompoundTag references() { return data.getCompoundOrEmpty("References"); }
	}
	record Part(Structure type, int references, List<StructurePiece> pieces) {}
	private final Cache<Column, Optional<Saved>> saved = CacheBuilder.newBuilder().maximumSize(8192).build();
	private final Cache<Column, CompoundTag> original = CacheBuilder.newBuilder().maximumSize(8192).build();
	private final Cache<Projection, Map<ChunkPos, List<Part>>> fragments = CacheBuilder.newBuilder().maximumSize(8192).build();
	private final Cache<Column, Map<Structure, StructureStart>> upgradeAnchors = CacheBuilder.newBuilder().maximumSize(8192).build();

	static Saved readSaved(RegionFileStorage region, ChunkPos pos) throws IOException {
		var fields = new CollectFields(new FieldSelector(StringTag.TYPE, "Status"),
			new FieldSelector(CompoundTag.TYPE, "structures"));
		region.scanChunk(pos, fields);
		if (!(fields.getResult() instanceof CompoundTag tag)) return null;
		var status = ChunkStatus.byName(tag.getStringOr("Status", "empty"));
		if (status.isBefore(ChunkStatus.STRUCTURE_STARTS)) return null;
		return new Saved(tag.getCompoundOrEmpty("structures"), status.isOrAfter(ChunkStatus.STRUCTURE_REFERENCES));
	}

	private Saved saved(Column column, Function<ChunkPos, Saved> read) {
		var cached = saved.getIfPresent(column);
		if (cached == null) {
			cached = Optional.ofNullable(read.apply(column.pos));
			saved.put(column, cached);
		}
		return cached.orElse(null);
	}

	private CompoundTag starts(ServerLevel level, Column column, Function<ChunkPos, Saved> read) {
		var snapshot = saved(column, read);
		if (snapshot != null) return snapshot.starts();
		var cached = original.getIfPresent(column);
		if (cached != null) return cached;
		if (!level.structureManager().shouldGenerateStructures()
			&& !(level.getChunkSource().getGenerator() instanceof BodyChunkGenerator body && body.inheritsTerrain())) return new CompoundTag();
		var chunk = new ProtoChunk(column.pos, UpgradeData.EMPTY, level, level.palettedContainerFactory(), null);
		var source = level.getChunkSource();
		var context = StructurePieceSerializationContext.fromLevel(level);
		source.getGenerator().createStructures(level.registryAccess(), source.getGeneratorState(), level.structureManager(),
			chunk, context.structureTemplateManager(), level.dimension());
		var registry = level.registryAccess().lookupOrThrow(Registries.STRUCTURE);
		var result = new CompoundTag();
		chunk.getAllStarts().forEach((type, start) -> {
			if (start.isValid()) result.put(registry.getKey(type).toString(), start.createTag(context, column.pos));
		});
		original.put(column, result);
		return result;
	}

	void collect(TerrainLineage.Remesh mesh, TerrainLineage.Source parent, TerrainResolver original, ServerLevel source,
			TerrainResolver destination, ServerLevel target, Function<ChunkPos, Saved> read, ChunkPos pos,
			TerrainResolver.Slice slice, Set<ChunkPos> visited, List<Part> found) {
		var anchors = new LinkedHashSet<ChunkPos>();
		var frame = slice.frame().coordinates();
		var bounds = slice.blocks();
		var a = frame.face().fromLocal(frame.local(StructureVolumes.min(bounds)));
		var b = frame.face().fromLocal(frame.local(StructureVolumes.max(bounds)));
		long radius = Math.min(b.y(), (long) Math.floor(parent.body().radius() + 32));
		if (radius < 0 || a.y() > radius || a.x() > radius || b.x() < -radius || a.z() > radius || b.z() < -radius) return;
		var first = frame.storage(frame.face().toLocal(new Cell(Math.max(-radius, a.x()), a.y(), Math.max(-radius, a.z()))));
		var last = frame.storage(frame.face().toLocal(new Cell(Math.min(radius, b.x()), b.y(), Math.min(radius, b.z()))));
		String sourceKey = source.dimension().identifier().toString();
		for (int x = first.getX() >> 4; x <= last.getX() >> 4; x++) for (int z = first.getZ() >> 4; z <= last.getZ() >> 4; z++) {
			var here = new ChunkPos(x, z);
			var snapshot = saved(new Column(sourceKey, here), read);
			if (snapshot != null && snapshot.hasReferences) {
				var refs = snapshot.references();
				for (var key : refs.keySet())
					for (long ref : refs.getLongArray(key).orElseThrow()) anchors.add(ChunkPos.unpack(ref));
			} else {
				for (int cx = x-REACH; cx <= x+REACH; cx++) for (int cz = z-REACH; cz <= z+REACH; cz++)
					anchors.add(new ChunkPos(cx, cz));
			}
		}
		for (var anchor : anchors) {
			if (!visited.add(anchor)) continue;
			var key = new Projection(target.dimension().identifier().toString(), new Column(sourceKey, anchor));
			var parts = fragments.getIfPresent(key);
			if (parts == null) {
				parts = project(mesh, parent, source, read, starts(source, key.source, read), anchor, original, destination, target);
				fragments.put(key, parts);
			}
			found.addAll(parts.getOrDefault(pos, List.of()));
		}
	}

	private Map<ChunkPos, List<Part>> project(TerrainLineage.Remesh mesh, TerrainLineage.Source parent, ServerLevel source,
			Function<ChunkPos, Saved> read, CompoundTag starts, ChunkPos anchor, TerrainResolver origin, TerrainResolver destination, ServerLevel target) {
		if (starts.isEmpty()) return Map.of();
		String sourceKey = source.dimension().identifier().toString();
		var groups = new HashMap<ChunkPos, List<Part>>();
		var registry = source.registryAccess().lookupOrThrow(Registries.STRUCTURE);
		int reach = REACH * 16;
		for (String name : starts.keySet()) {
			var start = starts.getCompoundOrEmpty(name);
			if (start.getStringOr("id", "").equals(StructureStart.INVALID_START_ID)) continue;
			var type = registry.getValue(Identifier.parse(name));
			if (type == null) continue; // Opaque structure data remains in the immutable source.
			var children = start.getListOrEmpty("Children");
			var pieces = new LinkedHashMap<ChunkPos, List<StructurePiece>>();
			var referenced = new HashMap<ChunkPos, Boolean>();
			for (int i = 0; i < children.size(); i++) {
				var child = children.getCompoundOrEmpty(i);
				var bounds = child.read("BB", BoundingBox.CODEC).orElseThrow();
				var originalPiece = InheritedStructurePiece.origin(parent.body().id(), anchor, i, child);
				var owner = origin.frameAt(GlobalPos.of(source.dimension(), bounds.getCenter()));
				if (owner == null) continue;
				var frame = owner.coordinates();
				var offset = parent.offset();
				var shifted = new TerrainFrame(frame.face(), frame.anchor().offset(-(long) offset.x, -(long) offset.y, -(long) offset.z), frame.origin());
				var frames = new ArrayList<TerrainFrame>();
				var indices = new HashMap<TerrainFrame, Integer>();
				if (source.dimension() != SolarWorld.dimension(parent.body().id()) && !originalPiece.contains("dimension")
					&& !child.getStringOr("id", "").equals("vanadium_worlds:inherited_piece"))
					originalPiece.putString("dimension", sourceKey);
				var visible = StructureVolumes.intersection(bounds, new BoundingBox(anchor.getMinBlockX()-reach, source.getMinY(),
					anchor.getMinBlockZ()-reach, anchor.getMaxBlockX()+reach, source.getMaxY(), anchor.getMaxBlockZ()+reach));
				if (visible == null) continue;
				StructureVolumes.partition(visible, (x, y, z) -> {
					var block = new BlockPos(x, y, z);
					if (origin.owner(frame.local(block)) != owner) return StructureVolumes.ABSENT;
					var cell = shifted.local(block);
					var p = new Vec3(cell.x(), cell.y(), cell.z());
					if (mesh.outside(p) || mesh.material(p) != parent) return StructureVolumes.ABSENT;
					var to = destination.owner(cell);
					if (to == null || to.container().dimension() != target.dimension()) return StructureVolumes.ABSENT;
					boolean hasReference = referenced.computeIfAbsent(new ChunkPos(x >> 4, z >> 4), cp -> {
						var snapshot = saved(new Column(sourceKey, cp), read);
						return snapshot == null || !snapshot.hasReferences || snapshot.references().getLongArray(name)
							.stream().anyMatch(refs -> Arrays.stream(refs).anyMatch(ref -> ref == anchor.pack()));
					});
					if (!hasReference) return StructureVolumes.ABSENT;
					return indices.computeIfAbsent(to.coordinates(), key -> { frames.add(key); return frames.size() - 1; });
				}, (index, box) -> InheritedStructurePiece.addFragment(pieces, shifted.boundsTo(frames.get(index), box), originalPiece));
			}
			pieces.forEach((pos, boxes) -> groups.computeIfAbsent(pos, ignored -> new ArrayList<>())
				.add(new Part(type, start.getIntOr("references", 0), List.copyOf(boxes))));
		}
		return groups;
	}

	static Map<Structure, StructureStart> assemble(ChunkPos pos, List<Part> parts) {
		if (parts.isEmpty()) return Map.of();
		var byType = new LinkedHashMap<Structure, List<StructurePiece>>();
		var counts = new HashMap<Structure, Integer>();
		for (var part : parts) {
			byType.computeIfAbsent(part.type, key -> new ArrayList<>()).addAll(part.pieces);
			counts.merge(part.type, part.references, Math::max);
		}
		var starts = new LinkedHashMap<Structure, StructureStart>();
		byType.forEach((type, pieces) -> starts.put(type, new StructureStart(type, pos,
			counts.get(type), new PiecesContainer(pieces))));
		return starts;
	}

	static void stamp(CompoundTag data, boolean generateStructures) {
		data.putInt(VERSION_TAG, VERSION);
		if (!generateStructures) data.putBoolean("vanadium:restored_saved_starts", true);
	}

	/** A previously saved chunk will never run the vanilla starts or references steps again. Restore just
	 * those two maps, using immutable ancestors; requesting another live chunk here could deadlock its loader. */
	boolean upgrade(String body, ServerLevel level, ChunkPos pos, Saved saved, Function<ChunkPos, Map<Structure, StructureStart>> project) {
		boolean generate = level.structureManager().shouldGenerateStructures();
		if (saved.data.contains(VERSION_TAG)) {
			int version = saved.data.getIntOr(VERSION_TAG, -1);
			if (version == VERSION && (generate || saved.data.getBooleanOr("vanadium:restored_saved_starts", false))) return false;
			if (version != VERSION && version != 1)
				throw new IllegalStateException("Unsupported inherited structures version in " + body + " " + pos);
			// Version 1 already restored the references, but could append an existing piece a second time.
			var starts = saved.starts();
			for (String name : starts.keySet()) mergeChildren(starts.getCompoundOrEmpty(name), new ListTag());
			if (generate) {
				stamp(saved.data, true);
				return true;
			}
		}
		var registry = level.registryAccess().lookupOrThrow(Registries.STRUCTURE);
		var starts = saved.starts();
		var references = saved.references();
		int reach = saved.hasReferences ? REACH : 0;
		for (int x = pos.x()-reach; x <= pos.x()+reach; x++) for (int z = pos.z()-reach; z <= pos.z()+reach; z++) {
			var anchor = new ChunkPos(x, z);
			var key = new Column(level.dimension().identifier().toString(), anchor);
			var candidates = upgradeAnchors.getIfPresent(key);
			if (candidates == null) {
				candidates = project.apply(anchor);
				upgradeAnchors.put(key, candidates);
			}
			for (var start : candidates.values()) {
				String name = registry.getKey(start.getStructure()).toString();
				if (anchor.equals(pos)) mergeStart(starts, name, start.createTag(StructurePieceSerializationContext.fromLevel(level), anchor));
				if (saved.hasReferences && start.getBoundingBox().intersects(pos.getMinBlockX(), pos.getMinBlockZ(), pos.getMaxBlockX(), pos.getMaxBlockZ())) {
					long[] refs = references.getLongArray(name).orElseGet(() -> new long[0]);
					if (Arrays.stream(refs).noneMatch(ref -> ref == anchor.pack())) {
						var extended = Arrays.copyOf(refs, refs.length + 1);
						extended[refs.length] = anchor.pack();
						references.putLongArray(name, extended);
					}
				}
			}
		}
		saved.data.put("starts", starts);
		if (saved.hasReferences) saved.data.put("References", references);
		stamp(saved.data, generate);
		return true;
	}

	/** Keep manually placed starts, map usage, and pieces already published by an earlier repair. */
	private static void mergeStart(CompoundTag starts, String name, CompoundTag inherited) {
		var existing = starts.getCompound(name);
		if (existing.isEmpty() || existing.get().getStringOr("id", "").equals(StructureStart.INVALID_START_ID)) {
			starts.put(name, inherited);
			return;
		}
		var start = existing.get();
		mergeChildren(start, inherited.getListOrEmpty("Children"));
		start.putInt("references", Math.max(start.getIntOr("references", 0), inherited.getIntOr("references", 0)));
	}

	// A portal room's spawner or a corridor's chest may have been placed since a cold structure query.
	// These bits describe the source generator, not a second fragment. Keep the first published payload.
	private record Fragment(String body, String dimension, long anchor, int index, BoundingBox box) {
		static Fragment of(Tag tag) {
			if (!(tag instanceof CompoundTag piece) || !piece.getStringOr("id", "").equals("vanadium_worlds:inherited_piece"))
				return null;
			var origin = piece.getCompound("vanadium:origin").orElseThrow();
			return new Fragment(origin.getString("body").orElseThrow(), origin.getStringOr("dimension", ""), origin.getLong("start").orElseThrow(),
				origin.getInt("index").orElseThrow(), piece.read("BB", BoundingBox.CODEC).orElseThrow());
		}
	}

	static void mergeChildren(CompoundTag start, ListTag additions) {
		if (!start.contains("Children") && additions.isEmpty()) return;
		var children = start.getListOrEmpty("Children");
		var present = new HashSet<Fragment>();
		children.removeIf(piece -> {
			var key = Fragment.of(piece);
			return key != null && !present.add(key);
		});
		for (var piece : additions) {
			var key = Fragment.of(piece);
			if (key == null || present.add(key)) children.add(piece);
		}
		start.put("Children", children);
	}
}
