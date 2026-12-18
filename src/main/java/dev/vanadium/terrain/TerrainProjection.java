package dev.vanadium.terrain;

import dev.vanadium.seam.SeamStates;
import dev.vanadium.space.TerrainBlockGeometry;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.protocol.game.ClientboundLevelChunkPacketData;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.piston.PistonMovingBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Finite read-only columns for one observer. The canonical backing chunks can be in separate levels. */
final class TerrainProjection {
	static final int MAX_COLUMNS = 128;
	private static final int MAX_PREFETCH_FRAMES = 4;

	record Read(ResourceKey<Level> dimension, ChunkPos chunk) {
		ServerLevel level(MinecraftServer server) {
			var level = server.getLevel(dimension);
			if (level == null) throw new IllegalStateException("Unavailable terrain container: " + dimension.identifier());
			return level;
		}

		@Nullable LevelChunk resident(MinecraftServer server) {
			return level(server).getChunkSource().getChunkNow(chunk.x(), chunk.z());
		}
	}

	record Part(Read read, TerrainResolver.Frame owner, TerrainFrame view, BoundingBox source) {}
	private record Area(TerrainFrame view, BoundingBox clip) {}

	static final class Column {
		private final ChunkPos pos;
		private final List<Area> areas = new ArrayList<>();
		private final List<Part> parts = new ArrayList<>();

		Column(ChunkPos pos) { this.pos = pos; }

		boolean sameArea(@Nullable Column other) { return other != null && areas.equals(other.areas) && parts.equals(other.parts); }

		private boolean covered(BlockPos pos) {
			for (var area : areas) if (area.clip.isInside(pos)) return true;
			return false;
		}

		boolean visible(TerrainFrame frame, BlockPos at) {
			for (var area : areas) if (area.view.equals(frame) && area.clip.isInside(at)) return true;
			return false;
		}

		boolean ready(MinecraftServer server) {
			for (var part : parts) if (part.read.resident(server) == null) return false;
			return true;
		}

		List<TerrainLightView> light(ServerLevel level, TerrainResolver bindings) {
			var sections = new java.util.TreeSet<Integer>();
			for (var area : areas) for (int y = area.clip.minY() >> 4; y <= area.clip.maxY() >> 4; y++) sections.add(y);
			var result = new ArrayList<TerrainLightView>(sections.size());
			for (int y : sections) {
				var section = SectionPos.of(pos, y);
				var low = section.origin();
				var high = low.offset(15, 15, 15);
				TerrainLightView.Layers layers = null;
				for (var area : areas) {
					if (!area.clip.isInside(low) || !area.clip.isInside(high)) continue;
					var cell = area.view.local(low);
					var owner = bindings.owner(cell);
					if (owner == null || owner.coordinates().face() != area.view.face() || bindings.legacy() != null) continue;
					var at = owner.coordinates().storage(cell);
					if (((at.getX() | at.getY() | at.getZ()) & 15) != 0) continue;
					// A page intersected with its owner's wedge is convex. Eight owned corners cover the whole section.
					boolean whole = true;
					for (int i = 1; i < 8; i++) if (bindings.owner(area.view.local(low.offset(
						(i & 1) * 15, (i >> 1 & 1) * 15, (i >> 2) * 15))) != owner) { whole = false; break; }
					if (whole) layers = TerrainLightView.Layers.read(level.getServer().getLevel(owner.container().dimension()), SectionPos.of(at));
				}
				if (layers == null) layers = mixedLight(level, bindings, section);
				result.add(layers.packet(y));
			}
			return result;
		}

		private TerrainLightView.Layers mixedLight(ServerLevel level, TerrainResolver bindings, SectionPos section) {
			var base = TerrainLightView.Layers.read(level, section);
			var sky = base.sky().copy();
			var block = base.block().copy();
			for (var area : areas) {
				int y0 = Math.max(section.minBlockY(), area.clip.minY()), y1 = Math.min(section.maxBlockY(), area.clip.maxY());
				if (y0 > y1) continue;
				for (var pos : BlockPos.betweenClosed(area.clip.minX(), y0, area.clip.minZ(), area.clip.maxX(), y1, area.clip.maxZ())) {
					var cell = area.view.local(pos);
					var owner = bindings.owner(cell);
					int s = 0, b = 0;
					if (owner != null) {
						var engine = level.getServer().getLevel(owner.container().dimension()).getLightEngine();
						var at = owner.coordinates().storage(cell);
						s = engine.getLayerListener(LightLayer.SKY).getLightValue(at);
						b = engine.getLayerListener(LightLayer.BLOCK).getLightValue(at);
					}
					int x = pos.getX() & 15, y = pos.getY() & 15, z = pos.getZ() & 15;
					sky.set(x, y, z, s);
					block.set(x, y, z, b);
				}
			}
			return new TerrainLightView.Layers(sky, block);
		}

		/** Only client update tags leave the server. No projected entity is registered, ticked or saved here. */
		ClientboundLevelChunkPacketData snapshot(ServerLevel level, TerrainResolver bindings) {
			var view = new LevelChunk(level, pos);
			var base = level.getChunkSource().getChunkNow(pos.x(), pos.z());
			if (base != null) {
				for (int i = 0; i < view.getSectionsCount(); i++) view.getSections()[i] = base.getSection(i).copy();
				for (var area : areas) clear(view, area.clip);
				for (var entity : base.getBlockEntities().values()) {
					var at = entity.getBlockPos();
					if (!covered(at)) copyEntity(view, at, base.getBlockState(at), entity, null, null);
				}
			}
			for (var part : parts) {
				var chunk = part.read.resident(level.getServer());
				if (chunk == null) throw new IllegalStateException("Lost terrain read ticket for " + part.read);
				var from = part.owner.coordinates();
				visitNonempty(chunk, part.source, at -> {
					var state = chunk.getBlockState(at);
					if (state.isAir()) return;
					var cell = from.local(at);
					if (!part.owner.equals(bindings.owner(cell))) return;
					var target = part.view.storage(cell);
					state = SeamStates.turnForMesh(state, from.face().ordinal(), part.view.face().ordinal());
					view.getSection(view.getSectionIndex(target.getY())).setBlockState(target.getX() & 15, target.getY() & 15,
						target.getZ() & 15, state, false);
					if (state.hasBlockEntity()) {
						var entity = chunk.getBlockEntity(at);
						if (entity != null) copyEntity(view, target, state, entity, from, part.view);
					}
				});
			}
			Heightmap.primeHeightmaps(view, Set.of(Heightmap.Types.WORLD_SURFACE, Heightmap.Types.MOTION_BLOCKING));
			return new ClientboundLevelChunkPacketData(view);
		}

		private static void clear(LevelChunk view, BoundingBox box) {
			visitNonempty(view, box, at -> view.getSection(view.getSectionIndex(at.getY())).setBlockState(
				at.getX() & 15, at.getY() & 15, at.getZ() & 15, Blocks.AIR.defaultBlockState(), false));
		}

		private static void visitNonempty(LevelChunk chunk, BoundingBox box, java.util.function.Consumer<BlockPos> visit) {
			for (int bottom = box.minY() & ~15; bottom <= box.maxY(); bottom += 16) {
				if (chunk.getSection(chunk.getSectionIndex(bottom)).hasOnlyAir()) continue;
				for (var pos : BlockPos.betweenClosed(box.minX(), Math.max(bottom, box.minY()), box.minZ(),
					box.maxX(), Math.min(bottom + 15, box.maxY()), box.maxZ())) visit.accept(pos);
			}
		}

		private static void copyEntity(LevelChunk view, BlockPos pos, BlockState state, BlockEntity entity,
				@Nullable TerrainFrame from, @Nullable TerrainFrame to) {
			var registries = view.getLevel().registryAccess();
			var data = entity.getUpdateTag(registries).copy();
			data.putString("id", BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(entity.getType()).toString());
			if (from != null && to != null) {
				data = TerrainBlockGeometry.remap(data, from, to);
				if (entity instanceof PistonMovingBlockEntity moving) {
					data.store("facing", Direction.LEGACY_ID_CODEC, from.directionTo(to, moving.getDirection()));
					data.store("blockState", BlockState.CODEC, SeamStates.turn(moving.getMovedState(), from.face().ordinal(), to.face().ordinal()));
				}
			}
			var copy = BlockEntity.loadStatic(pos, state, data, registries);
			if (copy != null) view.setBlockEntity(copy);
		}
	}

	final Map<ChunkPos, Column> columns = new LinkedHashMap<>();
	final Map<Read, Set<ChunkPos>> readers = new LinkedHashMap<>();

	TerrainProjection(TerrainManifest window, TerrainResolver bindings, ResourceKey<Level> dimension,
			TerrainFrame current, BlockPos position, int radius) {
		var cell = current.local(position);
		// Always offer the current frame first. Prefetch the physically closest neighbors, not the closest storage slots.
		var frames = window.pages().stream().filter(p -> p.container().dimension() == dimension)
			.sorted(Comparator.comparingLong(p -> distance(p.placement(), cell, current))).limit(1 + MAX_PREFETCH_FRAMES).toList();
		// Cover the player's view first, then share the remaining budget between neighbors ring by ring.
		var legacy = bindings.legacy();
		if (legacy != null && dimension == legacy.container().dimension()) {
			boolean space = current.origin().getX() == dev.vanadium.cube.SeamLayout.SPACE_X;
			int half = space ? dev.vanadium.cube.SeamLayout.SPACE_HALF : legacy.layout().spacing() / 2;
			int origin = current.origin().getX();
			for (int ring = 0; ring <= radius; ring++)
				addRing(legacy.container(), current, position, origin - half + (space ? 1 : 0), origin + half - 1,
					1 - half, half - 1, bindings, radius, ring);
		}
		for (var page : frames) {
			if (page.placement().frame().equals(current))
				for (int ring = 0; ring <= radius; ring++) addRing(page, cell, bindings, window.margin(), radius, ring);
		}
		for (int ring = 0; ring <= radius; ring++) for (var page : frames) {
			if (!page.placement().frame().equals(current)) addRing(page, cell, bindings, window.margin(), radius, ring);
		}
	}

	private void addRing(TerrainResolver.Page page, TerrainAddress.Cell cell, TerrainResolver bindings, int margin, int radius, int ring) {
		var placement = page.placement();
		var frame = placement.frame();
		var origin = placement.origin();
		int end = placement.grid().width() - 1 + margin;
		addRing(page.container(), frame, frame.storage(cell), origin.getX() - margin, origin.getX() + end,
			origin.getZ() - margin, origin.getZ() + end, bindings, radius, ring);
	}

	private void addRing(TerrainResolver.Container container, TerrainFrame frame, BlockPos center, int left, int right,
			int near, int far, TerrainResolver bindings, int radius, int ring) {
		int y0 = Math.max(container.minY(), (center.getY() & ~15) - radius * 16);
		int y1 = Math.min(container.maxY(), (center.getY() | 15) + radius * 16);
		if (y0 > y1) return;
		for (int dx = -ring; dx <= ring; dx++) for (int dz = -ring; dz <= ring; dz++) {
			if (Math.max(Math.abs(dx), Math.abs(dz)) != ring) continue;
			var pos = new ChunkPos((center.getX() >> 4) + dx, (center.getZ() >> 4) + dz);
			int x0 = Math.max(pos.getMinBlockX(), left), x1 = Math.min(pos.getMaxBlockX(), right);
			int z0 = Math.max(pos.getMinBlockZ(), near), z1 = Math.min(pos.getMaxBlockZ(), far);
			if (x0 > x1 || z0 > z1 || columns.size() == MAX_COLUMNS && !columns.containsKey(pos)) continue;
			var column = columns.computeIfAbsent(pos, Column::new);
			var box = new BoundingBox(x0, y0, z0, x1, y1, z1);
			column.areas.add(new Area(frame, box));
			for (var slice : bindings.visibleSources(frame, box)) {
				var b = slice.blocks();
				for (int x = b.minX() >> 4; x <= b.maxX() >> 4; x++) for (int z = b.minZ() >> 4; z <= b.maxZ() >> 4; z++) {
					var read = new Read(slice.frame().container().dimension(), new ChunkPos(x, z));
					var part = new BoundingBox(Math.max(b.minX(), x * 16), b.minY(), Math.max(b.minZ(), z * 16),
						Math.min(b.maxX(), x * 16 + 15), b.maxY(), Math.min(b.maxZ(), z * 16 + 15));
					column.parts.add(new Part(read, slice.frame(), frame, part));
					readers.computeIfAbsent(read, ignored -> new LinkedHashSet<>()).add(pos);
				}
			}
		}
	}

	private static long distance(TerrainPagePlacement page, TerrainAddress.Cell cell, TerrainFrame current) {
		if (page.frame().equals(current)) return -1;
		var relative = page.frame().storage(cell).subtract(page.origin());
		int w = page.grid().width() - 1, h = page.grid().height() - 1;
		return Math.max(0, Math.max(Math.max(-relative.getY(), relative.getY() - h), Math.max(
			Math.max(-relative.getX(), relative.getX() - w), Math.max(-relative.getZ(), relative.getZ() - w))));
	}
}
