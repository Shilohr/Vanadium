package dev.vanadium.worldgen;

import dev.vanadium.terrain.TerrainResolver;
import dev.vanadium.worldgen.PlanetSurface.Key;
import dev.vanadium.worldgen.PlanetSurface.Sample;
import dev.vanadium.worldgen.PlanetSurfaceStore.ColumnId;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import net.fabricmc.loader.api.FabricLoader;
import org.jspecify.annotations.Nullable;
import org.slf4j.LoggerFactory;

/** Worker-owned, per open surface. Disk tiles have no per-ray provenance and cannot seed this cache. */
final class OrbitalSamples {
	private static final int MAX_GRIDS = 16, MAX_COLUMNS = 8;
	private final LinkedHashMap<Key, Node[]> recent = new LinkedHashMap<>();
	private @Nullable Refinement refinement;
	private @Nullable TerrainResolver bindings;

	@FunctionalInterface
	interface Refinement {
		void inherit(int quadrant, Node[] child, Node[] parent, Node[] acrossX, Node[] acrossZ) throws Throwable;
	}

	/** Resolve the optional, erased grid API once, before any surface workers start. */
	static @Nullable Refinement findRefinement() {
		if (!"auto".equals(System.getProperty("vanadium.orbitalReuse", "auto"))
				|| !FabricLoader.getInstance().isModLoaded("beryllium")) return null;
		try {
			var grid = Class.forName("dev.beryllium.preview.RefinementGrid");
			var signature = MethodType.methodType(void.class, int.class,
				Object[].class, Object[].class, Object[].class, Object[].class);
			var inherit = MethodHandles.publicLookup().findStatic(grid, "inherit", signature);
			return (q, child, parent, x, z) -> inherit.invoke(q, child, parent, x, z);
		} catch (ReflectiveOperationException | LinkageError unavailable) {
			// Earlier Beryllium versions only provide palette packing.
			return null;
		}
	}

	OrbitalSamples(@Nullable Refinement refinement) {
		this.refinement = refinement;
	}

	boolean enabled() {
		return refinement != null;
	}

	record Node(Sample sample, List<ColumnId> columns) {
		static @Nullable Node capture(Sample sample, Set<ColumnId> columns) {
			// Long traces still contribute every dependency to their tile, but are not retained for reuse.
			return columns.size() <= MAX_COLUMNS ? new Node(sample, List.copyOf(columns)) : null;
		}
	}

	void clear() {
		recent.clear();
		bindings = null;
	}

	Node @Nullable [] begin(Key key, @Nullable TerrainResolver resolver) {
		if (refinement == null) return null;
		if (bindings != resolver) {
			clear();
			bindings = resolver;
		}
		var nodes = new Node[PlanetSurface.SAMPLES];
		if (key.level() > 0) {
			var parent = key.parent();
			int quadrant = (key.x() & 1) | (key.z() & 1) << 1;
			try {
				refinement.inherit(quadrant, nodes, recent.get(parent),
					recent.get(parent.child(quadrant ^ 1)), recent.get(parent.child(quadrant ^ 2)));
			} catch (Throwable failure) {
				if (failure instanceof Error error && !(error instanceof LinkageError)) throw error;
				// A failed call may have partially populated this grid. Recompute the whole tile.
				refinement = null;
				clear();
				LoggerFactory.getLogger("vanadium").warn("Disabling orbital sample reuse for this surface", failure);
				return null;
			}
		}
		return nodes;
	}

	/** Publish only after all row writers have joined, and only within the original binding revision. */
	void publish(Key key, Node[] nodes, @Nullable TerrainResolver resolver) {
		if (bindings != resolver) {
			clear();
			return;
		}
		recent.putLast(key, nodes);
		if (recent.size() > MAX_GRIDS) recent.pollFirstEntry();
	}
}
