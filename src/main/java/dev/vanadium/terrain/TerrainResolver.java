package dev.vanadium.terrain;

import dev.vanadium.cube.SeamLayout;
import dev.vanadium.terrain.TerrainAddress.Cell;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable storage bindings for one terrain lattice. A frame can describe a neighbor outside
 * its own page; only {@link #owner} selects storage for that cell. Lookups never load chunks.
 */
public final class TerrainResolver {
	public record Container(ResourceKey<Level> dimension, int minY, int maxY) {
		public Container {
			Objects.requireNonNull(dimension);
			if (minY > maxY) throw new IllegalArgumentException("Empty build height");
		}
	}

	public record Frame(Container container, TerrainFrame coordinates) {
		public GlobalPos storage(Cell cell) {
			return GlobalPos.of(container.dimension(), coordinates.storage(cell));
		}
	}

	public record Legacy(Container container, LegacyTerrainLayout layout) {}
	public record Page(Container container, TerrainPagePlacement placement) {}
	public record Slice(Frame frame, BoundingBox blocks) {}
	/** One owned interval along a face's outward sky ray (inclusive storage heights). */
	public record Band(Frame frame, int x, int z, int minY, int maxY, long bottom) {
		public long top() { return Math.addExact(bottom, maxY - minY); }
	}
	private record Tile(TerrainFace face, long u, long v) {}
	public record Route(Frame source, Frame owner, Cell cell) {
		public GlobalPos destination() { return owner.storage(cell); }
	}

	private record Slot(Frame frame, int x, int z, int size) {
		boolean contains(int blockX, int blockZ) {
			return blockX >= x && blockX < x + size && blockZ >= z && blockZ < z + size;
		}

		boolean intersects(Slot other) {
			return x < other.x + other.size && other.x < x + size && z < other.z + other.size && other.z < z + size;
		}
	}

	private final String terrain;
	private final @Nullable Legacy legacy;
	private final Frame[] legacyFrames;
	private final @Nullable TerrainPages grid;
	private final @Nullable TerrainEnvelope generation;
	private final Map<TerrainPages.Key, Frame> pages = new HashMap<>();
	private final Map<Tile, List<Frame>> stacks = new HashMap<>();
	private final Map<ResourceKey<Level>, Map<Long, List<Slot>>> columns = new HashMap<>();
	private final int slotWidth;
	private final int margin;

	public static TerrainResolver legacy(String terrain, ServerLevel level, SeamLayout layout) {
		var container = new Container(level.dimension(), level.getMinY(), level.getMaxY());
		return new TerrainResolver(terrain, new Legacy(container, LegacyTerrainLayout.capture(terrain, layout)), null, List.of(), 0);
	}

	/** The horizontal margin lets ordinary relative reads infer their source frame at a page edge. */
	public TerrainResolver(String terrain, @Nullable Legacy legacy, @Nullable TerrainPages grid, List<Page> bindings, int margin) {
		this(terrain, legacy, grid, bindings, margin, null);
	}

	TerrainResolver(String terrain, @Nullable Legacy legacy, @Nullable TerrainPages grid, List<Page> bindings, int margin, @Nullable TerrainEnvelope generation) {
		new TerrainAddress(terrain, new Cell(0, 0, 0));
		this.terrain = terrain;
		this.legacy = legacy;
		this.grid = grid;
		this.generation = generation;
		this.margin = margin;
		if (margin < 0 || grid == null && !bindings.isEmpty()) throw new IllegalArgumentException("Invalid page layout");
		slotWidth = grid == null ? 1 : Math.addExact(grid.width(), Math.multiplyExact(2, margin));
		int regions = legacy == null ? 0 : SeamLayout.FACES.length + (legacy.layout().space() ? 1 : 0);
		legacyFrames = new Frame[regions];
		if (legacy != null) {
			if (!terrain.equals(legacy.layout().terrain())) throw new IllegalArgumentException("Different legacy lattice");
			for (int i = 0; i < legacyFrames.length; i++) legacyFrames[i] = new Frame(legacy.container(), legacy.layout().frame(i));
		}
		for (var page : bindings) index(page, margin);
		stacks.values().forEach(stack -> stack.sort(java.util.Comparator.comparingLong(TerrainResolver::anchorHeight)));
	}

	private void index(Page page, int margin) {
		var placement = page.placement();
		var container = page.container();
		var origin = placement.origin();
		if (!placement.grid().equals(grid) || origin.getY() < container.minY()
			|| origin.getY() + grid.height() - 1 > container.maxY())
			throw new IllegalArgumentException("Page does not fit its container");
		if (legacy != null && legacy.container().dimension().equals(container.dimension()))
			throw new IllegalArgumentException("Cannot reuse a legacy container for page slots");
		// Check both ends before accepting a binding. An unreachable far corner cannot be published.
		grid.local(placement.page(), new BlockPos(grid.width() - 1, grid.height() - 1, grid.width() - 1));
		var frame = new Frame(container, placement.frame());
		if (pages.putIfAbsent(placement.page(), frame) != null) throw new IllegalArgumentException("Duplicate logical page");
		var key = placement.page();
		stacks.computeIfAbsent(new Tile(key.face(), key.u(), key.v()), ignored -> new ArrayList<>()).add(frame);
		var slot = new Slot(frame, Math.subtractExact(origin.getX(), margin), Math.subtractExact(origin.getZ(), margin), slotWidth);
		int endX = Math.addExact(slot.x, slotWidth - 1), endZ = Math.addExact(slot.z, slotWidth - 1);
		if (slot.x < -30_000_000 || slot.z < -30_000_000 || endX >= 30_000_000 || endZ >= 30_000_000)
			throw new IllegalArgumentException("Page margin exceeds Minecraft's coordinate range");
		var index = columns.computeIfAbsent(container.dimension(), ignored -> new HashMap<>());
		for (int x = Math.floorDiv(slot.x, slotWidth); x <= Math.floorDiv(endX, slotWidth); x++) {
			for (int z = Math.floorDiv(slot.z, slotWidth); z <= Math.floorDiv(endZ, slotWidth); z++) {
				var bucket = index.computeIfAbsent(ChunkPos.pack(x, z), ignored -> new ArrayList<>());
				if (bucket.stream().anyMatch(slot::intersects)) throw new IllegalArgumentException("Overlapping storage columns");
				bucket.add(slot);
			}
		}
	}

	public boolean hasPages() { return !pages.isEmpty(); }
	public @Nullable Legacy legacy() { return legacy; }
	public @Nullable TerrainEnvelope generation() { return generation; }
	public @Nullable Frame space() {
		return legacyFrames.length > SeamLayout.SPACE ? legacyFrames[SeamLayout.SPACE] : null;
	}

	boolean hasPageStack(TerrainFace face, Cell oriented) {
		return grid != null && stacks.containsKey(new Tile(face, Math.floorDiv(oriented.x(), grid.width()), Math.floorDiv(oriented.z(), grid.width())));
	}

	private static long anchorHeight(Frame frame) {
		var coordinates = frame.coordinates();
		return coordinates.face().fromLocal(coordinates.anchor()).y();
	}

	/** Only allocated intervals are visited, even when the distance between bands exceeds the packed coordinate range. */
	public List<Band> skyBands(TerrainFace face, long u, long v) {
		long edge = Math.max(Math.abs(u), Math.abs(v));
		if (TerrainFace.owner(face.toLocal(new Cell(u, edge, v))) != face) {
			if (edge == Long.MAX_VALUE) return List.of();
			edge++;
		}
		var result = new ArrayList<Band>();
		long legacyMin = 1, legacyMax = 0;
		if (legacy != null) {
			long half = legacy.layout().spacing() / 2;
			if (u >= -half && u < half && v > -half && v < half) {
				legacyMin = Math.max(edge, (long) legacy.container.minY - legacy.layout.centerY());
				legacyMax = (long) legacy.container.maxY - legacy.layout.centerY();
				addBand(result, legacyFrames[face.ordinal()], u, v, legacyMin, legacyMax);
			}
		}
		if (grid == null) return result;
		var stack = stacks.get(new Tile(face, Math.floorDiv(u, grid.width()), Math.floorDiv(v, grid.width())));
		if (stack != null) for (var frame : stack) {
			long base = anchorHeight(frame);
			long lo = Math.max(edge, base), hi = Math.addExact(base, grid.height() - 1);
			if (legacyMin > legacyMax || hi < legacyMin || lo > legacyMax) addBand(result, frame, u, v, lo, hi);
			else {
				addBand(result, frame, u, v, lo, legacyMin - 1);
				addBand(result, frame, u, v, legacyMax + 1, hi);
			}
		}
		if (legacyMin <= legacyMax) result.sort(java.util.Comparator.comparingLong(Band::bottom));
		return result;
	}

	private static void addBand(List<Band> bands, Frame frame, long u, long v, long lo, long hi) {
		if (lo > hi) return;
		var coords = frame.coordinates();
		var pos = coords.storage(coords.face().toLocal(new Cell(u, lo, v)));
		bands.add(new Band(frame, pos.getX(), pos.getZ(), pos.getY(), Math.toIntExact(pos.getY() + (hi - lo)), lo));
	}

	/** At most two tiles on each axis per face. The cost is independent of how many pages the world has accrued. */
	public @Nullable TerrainManifest nearby(Cell cell) {
		if (pages.isEmpty()) return null;
		int reach = Math.min(80, Math.min(grid.width(), grid.height()) / 2);
		var localPages = new ArrayList<Page>();
		for (var face : TerrainFace.values()) {
			var p = face.fromLocal(cell);
			for (long u = firstTile(p.x(), reach, grid.width()); u <= lastTile(p.x(), reach, grid.width()); u++) {
				for (long h = firstTile(p.y(), reach, grid.height()); h <= lastTile(p.y(), reach, grid.height()); h++) {
					for (long v = firstTile(p.z(), reach, grid.width()); v <= lastTile(p.z(), reach, grid.width()); v++) {
						var key = new TerrainPages.Key(face, u, h, v);
						var frame = pages.get(key);
						if (frame != null) localPages.add(new Page(frame.container, new TerrainPagePlacement(grid, key, frame.coordinates.origin())));
					}
				}
			}
		}
		return localPages.isEmpty() ? null : new TerrainManifest(terrain, legacy, grid, margin, localPages, generation);
	}

	private static long firstTile(long value, int reach, int size) {
		return Math.floorDiv(Math.max(-Long.MAX_VALUE + reach, value) - reach, size);
	}

	private static long lastTile(long value, int reach, int size) {
		return Math.floorDiv(Math.min(Long.MAX_VALUE - reach, value) + reach, size);
	}

	/** Physical provenance, including a space-strip or page-edge alias. Null means outside this binding. */
	public @Nullable Frame frameAt(GlobalPos stored) {
		if (legacy != null && legacy.container().dimension().equals(stored.dimension())) {
			int region = legacy.layout().regionAt(stored.pos());
			return region < 0 ? null : legacyFrames[region];
		}
		return pageFrameAt(stored.dimension(), stored.pos());
	}

	public @Nullable Frame pageFrameAt(ResourceKey<Level> dimension, BlockPos pos) {
		return pageFrameAt(dimension, pos.getX(), pos.getZ());
	}

	public @Nullable Frame pageFrameAt(ResourceKey<Level> dimension, int x, int z) {
		var index = columns.get(dimension);
		if (index == null) return null;
		var bucket = index.get(ChunkPos.pack(Math.floorDiv(x, slotWidth), Math.floorDiv(z, slotWidth)));
		if (bucket != null) for (var slot : bucket) if (slot.contains(x, z)) return slot.frame;
		return null;
	}

	public @Nullable TerrainAddress decode(GlobalPos stored) {
		var frame = frameAt(stored);
		return frame == null ? null : new TerrainAddress(terrain, frame.coordinates.local(stored.pos()));
	}

	/** Unbound cells remain unresolved. An absent page is neither a second owner nor proof of empty terrain. */
	public @Nullable Frame owner(TerrainAddress address) {
		if (!terrain.equals(address.terrain())) throw new IllegalArgumentException("Different terrain lattice");
		return owner(address.cell());
	}

	/** Select storage for a cell already decoded in this resolver's lattice. */
	public @Nullable Frame owner(Cell local) {
		if (legacy != null) {
			var face = TerrainFace.owner(local);
			var p = face.fromLocal(local);
			long half = legacy.layout().spacing() / 2;
			long center = legacy.layout().centerY();
			if (p.x() >= -half && p.x() < half && p.z() > -half && p.z() < half
				&& p.y() >= legacy.container().minY() - center && p.y() <= legacy.container().maxY() - center)
				return legacyFrames[face.ordinal()];
		}
		return grid == null ? null : pages.get(grid.locate(local).page());
	}

	public @Nullable GlobalPos resolve(TerrainAddress address) {
		var frame = owner(address);
		return frame == null ? null : frame.storage(address.cell());
	}

	/** A typed endpoint in a storage frame, including a neighboring block outside that frame. */
	public @Nullable Route route(GlobalPos stored) {
		var source = frameAt(stored);
		if (source == null) return null;
		var cell = source.coordinates.local(stored.pos());
		var owner = owner(cell);
		return owner == null ? null : new Route(source, owner, cell);
	}

	/** Intersect in body-local longs before projecting into a container's bounded integer coordinates. */
	public List<Slice> visibleSources(TerrainFrame view, BoundingBox bounds) {
		var low = view.local(new BlockPos(bounds.minX(), bounds.minY(), bounds.minZ()));
		var high = view.local(new BlockPos(bounds.maxX(), bounds.maxY(), bounds.maxZ()));
		var slices = new ArrayList<Slice>();
		for (var frame : pages.values()) {
			var origin = frame.coordinates.origin();
			clip(slices, frame, origin, origin.offset(grid.width() - 1, grid.height() - 1, grid.width() - 1), low, high);
		}
		if (legacy != null) {
			int half = legacy.layout().spacing() / 2;
			for (var face : TerrainFace.values()) {
				var frame = legacyFrames[face.ordinal()];
				int x = frame.coordinates.origin().getX();
				clip(slices, frame, new BlockPos(x - half, frame.container.minY, 1 - half),
					new BlockPos(x + half - 1, frame.container.maxY, half - 1), low, high);
			}
		}
		return slices;
	}

	/** Physical storage bounds of a generation column, excluding the read-only margin and the empty underside. */
	public @Nullable Slice generationColumn(ResourceKey<Level> dimension, ChunkPos chunk) {
		var at = new BlockPos(chunk.getMiddleBlockX(), 0, chunk.getMiddleBlockZ());
		var frame = frameAt(GlobalPos.of(dimension, at));
		if (frame == null) return null;
		int x0 = chunk.getMinBlockX(), z0 = chunk.getMinBlockZ(), x1 = chunk.getMaxBlockX(), z1 = chunk.getMaxBlockZ();
		int y0 = frame.container.minY, y1 = frame.container.maxY;
		var coords = frame.coordinates;
		if (legacy != null && dimension == legacy.container.dimension()) {
			if (legacy.layout.regionAt(at) == SeamLayout.SPACE) return null;
		} else {
			var origin = coords.origin();
			x0 = Math.max(x0, origin.getX()); z0 = Math.max(z0, origin.getZ());
			x1 = Math.min(x1, origin.getX() + grid.width() - 1); z1 = Math.min(z1, origin.getZ() + grid.width() - 1);
			if (x0 > x1 || z0 > z1) return null;
			y0 = origin.getY(); y1 = y0 + grid.height() - 1;
		}
		var a = coords.face().fromLocal(coords.local(new BlockPos(x0, y0, z0)));
		var b = coords.face().fromLocal(coords.local(new BlockPos(x1, y1, z1)));
		long u = Math.clamp(0L, a.x(), b.x()), v = Math.clamp(0L, a.z(), b.z());
		long bottom = Math.max(a.y(), Math.max(Math.absExact(u), Math.absExact(v)));
		long top = generation == null ? b.y() : Math.min(b.y(), generation.ceiling(u, v));
		if (bottom > top) return null;
		return new Slice(frame, new BoundingBox(x0, (int) (y0 + bottom - a.y()), z0, x1, (int) (y0 + top - a.y()), z1));
	}

	private static void clip(List<Slice> slices, Frame frame, BlockPos first, BlockPos last, Cell a, Cell b) {
		var coordinates = frame.coordinates;
		var face = coordinates.face();
		var lo = face.fromLocal(coordinates.local(first));
		var hi = face.fromLocal(coordinates.local(last));
		var p = face.fromLocal(a);
		var q = face.fromLocal(b);
		long u0 = Math.max(lo.x(), Math.min(p.x(), q.x())), u1 = Math.min(hi.x(), Math.max(p.x(), q.x()));
		long h0 = Math.max(lo.y(), Math.min(p.y(), q.y())), h1 = Math.min(hi.y(), Math.max(p.y(), q.y()));
		long v0 = Math.max(lo.z(), Math.min(p.z(), q.z())), v1 = Math.min(hi.z(), Math.max(p.z(), q.z()));
		if (u0 > u1 || h0 > h1 || v0 > v1) return;
		// The outermost height, nearest the central axis, is the easiest cell for this face to own.
		var nearest = face.toLocal(new Cell(Math.clamp(0L, u0, u1), h1, Math.clamp(0L, v0, v1)));
		if (TerrainFace.owner(nearest) != face) return;
		slices.add(new Slice(frame, BoundingBox.fromCorners(coordinates.storage(face.toLocal(new Cell(u0, h0, v0))),
			coordinates.storage(face.toLocal(new Cell(u1, h1, v1))))));
	}

	/**
	 * Physical portions of allocated pages and the original upright face that intersect a search column.
	 * Height is unbounded in the caller's frame, not the page's frame. Clipping in that
	 * frame before projecting back also handles perpendicular pages and far-away anchors.
	 */
	public List<Slice> pageColumn(TerrainFace up, Cell target, int radius) {
		if (radius < 0) throw new IllegalArgumentException("Negative search radius");
		var slices = new ArrayList<Slice>();
		var center = up.fromLocal(target);
		long left = Math.max(center.x(), -Long.MAX_VALUE + radius) - radius;
		long right = Math.min(center.x(), Long.MAX_VALUE - radius) + radius;
		long near = Math.max(center.z(), -Long.MAX_VALUE + radius) - radius;
		long far = Math.min(center.z(), Long.MAX_VALUE - radius) + radius;
		if (legacy != null) {
			var frame = legacyFrames[up.ordinal()];
			var container = frame.container();
			long half = legacy.layout().spacing() / 2;
			long x0 = Math.max(-half, left), x1 = Math.min(half - 1, right);
			long z0 = Math.max(1 - half, near), z1 = Math.min(half - 1, far);
			if (x0 <= x1 && z0 <= z1) {
				int origin = frame.coordinates().origin().getX();
				slices.add(new Slice(frame, new BoundingBox(Math.toIntExact(origin + x0), container.minY(), (int) z0,
					Math.toIntExact(origin + x1), container.maxY(), (int) z1)));
			}
		}
		for (var frame : pages.values()) {
			var coordinates = frame.coordinates;
			var a = up.fromLocal(coordinates.anchor());
			var corner = coordinates.origin().offset(grid.width() - 1, grid.height() - 1, grid.width() - 1);
			var b = up.fromLocal(coordinates.local(corner));
			long x0 = Math.max(left, Math.min(a.x(), b.x())), x1 = Math.min(right, Math.max(a.x(), b.x()));
			long z0 = Math.max(near, Math.min(a.z(), b.z())), z1 = Math.min(far, Math.max(a.z(), b.z()));
			if (x0 > x1 || z0 > z1) continue;
			var low = up.toLocal(new Cell(x0, Math.min(a.y(), b.y()), z0));
			var high = up.toLocal(new Cell(x1, Math.max(a.y(), b.y()), z1));
			slices.add(new Slice(frame, BoundingBox.fromCorners(coordinates.storage(low), coordinates.storage(high))));
		}
		return slices;
	}
}
