package dev.vanadium.worldgen;

import dev.vanadium.cube.CubePlanetMath;
import dev.vanadium.space.TerrainLineage.SurfaceEstimate;
import dev.vanadium.terrain.TerrainAddress.Cell;
import dev.vanadium.terrain.TerrainEnvelope;
import dev.vanadium.terrain.TerrainFace;
import dev.vanadium.terrain.TerrainFrame;
import dev.vanadium.terrain.TerrainResolver;
import dev.vanadium.worldgen.PlanetSurface.Key;
import dev.vanadium.worldgen.PlanetSurface.Sample;
import dev.vanadium.worldgen.PlanetSurfaceStore.ColumnId;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Map;
import java.util.Set;

/** Read the surface along an orbital ray, independently of the dimensions in which its cells are stored. */
final class GeneratedSurface {
	static final Sample EMPTY = new Sample(0, 0, 0);

	private GeneratedSurface() {}

	/** Captured heights are relative to the chart anchor. Keep small half-block offsets exact on disk. */
	static double height(TerrainFrame frame, Sample sample) {
		return sample.flags() == 0 ? Double.NEGATIVE_INFINITY : frame.face().fromLocal(frame.anchor()).y() + (double) sample.height();
	}

	record Roof(TerrainFace face, long u, long v, double low, double high) {}

	/** Clip once per tile. Keep traversal order: an earlier hit changes subsequent traces and their dependencies. */
	static Collection<Roof> candidates(Key key, Collection<Roof> roofs) {
		if (roofs.isEmpty()) return roofs;
		var result = new ArrayList<Roof>();
		for (var roof : roofs) {
			// Signed axis permutations preserve an axis-aligned box. Include sides, not just the top.
			var a = roof.face.toLocal(new Vec3(roof.u - .5, roof.low, roof.v - .5));
			var b = roof.face.toLocal(new Vec3(roof.u + 15.5, roof.high, roof.v + 15.5));
			int axis = key.face() / 2;
			int sign = (key.face() & 1) == 0 ? 1 : -1;
			double t0 = sign * (axis == 0 ? a.x : axis == 1 ? a.y : a.z);
			double t1 = sign * (axis == 0 ? b.x : axis == 1 ? b.y : b.z);
			double near = Math.max(0, Math.min(t0, t1)), far = Math.max(t0, t1);
			if (far < near) continue;
			if (!overlaps(near, far, key.u(0), key.u(PlanetSurface.CELLS), axis == 0 ? a.y : a.x, axis == 0 ? b.y : b.x)) continue;
			if (!overlaps(near, far, key.v(0), key.v(PlanetSurface.CELLS), axis == 2 ? a.y : a.z, axis == 2 ? b.y : b.z)) continue;
			result.add(roof);
		}
		return result;
	}

	// For every ray in the tile, the transverse coordinate is slope * t. Its extrema
	// occur at the interval ends. Round outwards and leave boundary ties to the exact slab test.
	private static boolean overlaps(double near, double far, double minSlope, double maxSlope, double a, double b) {
		double low = minSlope * (minSlope < 0 ? far : near);
		double high = maxSlope * (maxSlope < 0 ? near : far);
		return Math.nextDown(low) <= Math.max(a, b) && Math.nextUp(high) >= Math.min(a, b);
	}

	/** Bound every solid represented by this column image, including the sides of high and overhanging builds. */
	static @Nullable Roof roof(TerrainResolver.Frame owner, ChunkPos chunk, Sample[] data) {
		var frame = owner.coordinates();
		var first = frame.face().fromLocal(frame.local(new BlockPos(chunk.getMinBlockX(), 0, chunk.getMinBlockZ())));
		double low = Math.max(-.5, first.y() + (double) owner.container().minY() - .5);
		double high = Double.NEGATIVE_INFINITY;
		for (var sample : data) high = Math.max(high, height(frame, sample));
		return high < low ? null : new Roof(frame.face(), first.x(), first.z(), low, high);
	}

	static Sample sample(SurfaceEstimate estimate, TerrainResolver resolver, Vec3 direction, Set<ColumnId> dependencies,
			Map<ColumnId, Sample[]> snapshots, Collection<Roof> roofs) {
		var body = estimate.body();
		// The rounded-cube distance is monotone on a ray from the centre. Two extra blocks cover voxel corners.
		long low = 0, high = (long) Math.ceil(body.radius()) + TerrainEnvelope.CRUST_MARGIN + 2;
		while (low < high) {
			long mid = low + (high - low) / 2;
			Vec3 p = direction.scale(mid);
			if (CubePlanetMath.roundedCubeDistance(p.x, p.y, p.z, body.radius(), body.rounding()) > TerrainEnvelope.CRUST_MARGIN + 1)
				high = mid;
			else low = mid + 1;
		}
		Sample hit = null;
		double nearest = 0;
		for (var roof : roofs) {
			var d = roof.face.fromLocal(direction);
			if (d.y <= 0 || roof.high / d.y <= nearest) continue;
			double entry = Math.min(roof.high / d.y, Math.min(far(d.x, roof.u), far(d.z, roof.v)));
			double exit = Math.max(nearest, Math.max(roof.low / d.y, Math.max(near(d.x, roof.u), near(d.z, roof.v))));
			if (entry <= exit) continue;
			var raised = trace(estimate, resolver, direction, entry, exit, true, dependencies, snapshots);
			if (raised != null) {
				hit = raised;
				nearest = body.radius() + raised.height();
			}
		}
		var generated = trace(estimate, resolver, direction, high, nearest, false, dependencies, snapshots);
		if (generated != null) return generated;
		return hit == null ? new Sample((float) (0.5 - body.radius()), body.material().color, 0) : hit;
	}

	private static double near(double d, long first) {
		if (d == 0) return first <= 0 && first + 16 > 0 ? 0 : Double.POSITIVE_INFINITY;
		return (d > 0 ? first - .5 : first + 15.5) / d;
	}

	private static double far(double d, long first) {
		if (d == 0) return Double.POSITIVE_INFINITY;
		return (d > 0 ? first + 15.5 : first - .5) / d;
	}

	/** Step exactly to voxel faces. At an edge all tied axes advance together, once. */
	private static @Nullable Sample trace(SurfaceEstimate estimate, TerrainResolver resolver, Vec3 d, double entry, double exit,
			boolean exactOnly, Set<ColumnId> dependencies, Map<ColumnId, Sample[]> snapshots) {
		int sx = (int) Math.signum(d.x), sy = (int) Math.signum(d.y), sz = (int) Math.signum(d.z);
		var cell = new Cell(Math.round(d.x * entry), Math.round(d.y * entry), Math.round(d.z * entry));
		int steps = 0;
		while (entry > exit) {
			// Empty cavities between accreted bodies may be hundreds of thousands of voxels wide. Only skip
			// intervals proved empty by the procedural history; exact column images have their own pass above.
			if (!exactOnly && ++steps == 16) {
				steps = 0;
				for (double span = (entry - exit) / 2; span > 8; span /= 2) {
					if (!estimate.empty(d.scale(entry - span / 2), span / 2 + 1)) continue;
					entry -= span;
					cell = new Cell(Math.round(d.x * entry), Math.round(d.y * entry), Math.round(d.z * entry));
					break;
				}
			}
			double x = sx == 0 ? -1 : (cell.x() - .5 * sx) / d.x;
			double y = sy == 0 ? -1 : (cell.y() - .5 * sy) / d.y;
			double z = sz == 0 ? -1 : (cell.z() - .5 * sz) / d.z;
			double next = Math.max(x, Math.max(y, z));
			if (entry > next) {
				var sample = at(estimate, resolver, cell, exactOnly, dependencies, snapshots);
				if (sample != null) return new Sample((float) (entry - estimate.body().radius()), sample.color(), sample.flags());
			}
			cell = cell.offset(next == x ? -sx : 0, next == y ? -sy : 0, next == z ? -sz : 0);
			entry = next;
		}
		return null;
	}

	private static @Nullable Sample at(SurfaceEstimate estimate, TerrainResolver resolver, Cell cell, boolean exactOnly,
			Set<ColumnId> dependencies, Map<ColumnId, Sample[]> snapshots) {
		var owner = resolver.owner(cell);
		if (owner != null) {
			var frame = owner.coordinates();
			var pos = frame.storage(cell);
			var id = new ColumnId(owner.container().dimension(), ChunkPos.pack(pos));
			dependencies.add(id);
			var data = snapshots.get(id);
			if (data != null) {
				var column = data[(pos.getZ() & 15) * 16 + (pos.getX() & 15)];
				return column.flags() != 0 && pos.getY() - (long) frame.origin().getY() < column.height() ? column : null;
			}
		}
		if (exactOnly) return null;
		var state = estimate.block(new Vec3(cell.x(), cell.y(), cell.z()));
		if (state.isAir()) return null;
		boolean water = state.is(Blocks.WATER);
		return new Sample(0, water ? 0x3f76e4 : estimate.body().material().color, water ? PlanetSurface.WATER : 0);
	}
}
