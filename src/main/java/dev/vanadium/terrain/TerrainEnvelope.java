package dev.vanadium.terrain;

import dev.vanadium.cube.CubePlanetMath;
import dev.vanadium.terrain.TerrainAddress.Cell;
import java.util.List;

/** Finite support of the procedural crust and surviving impact material, in body-local cells. Edits may lie outside it. */
public record TerrainEnvelope(double radius, double rounding) {
	public static final int CRUST_MARGIN = 16;

	public TerrainEnvelope {
		if (!Double.isFinite(radius) || radius <= 0 || radius > 1e12
			|| !Double.isFinite(rounding) || rounding < 0 || rounding > radius)
			throw new IllegalArgumentException("Invalid rounded terrain envelope");
	}

	/** Highest potentially generated cell along an outward face ray; -1 means the whole wedge column is empty. */
	public long ceiling(long u, long v) {
		long low = Math.max(Math.absExact(u), Math.absExact(v));
		long high = (long) Math.ceil(radius + CRUST_MARGIN);
		if (low > high || outside(u, low, v)) return -1;
		// The signed distance to a rounded cube is nondecreasing along this ray.
		while (low < high) {
			long mid = low + (high - low + 1) / 2;
			if (outside(u, mid, v)) high = mid - 1;
			else low = mid;
		}
		return low;
	}

	private boolean outside(long u, long h, long v) {
		return CubePlanetMath.roundedCubeDistance(u, h, v, radius, rounding) > CRUST_MARGIN;
	}

	public double altitude(Cell cell) {
		return CubePlanetMath.roundedCubeDistance(cell.x(), cell.y(), cell.z(), radius, rounding);
	}

	/** Skip published intervals (including edited air); never walk the space between sparse bands. */
	public long highestUnbound(TerrainFace face, long u, long v, List<TerrainResolver.Band> bands) {
		long top = ceiling(u, v);
		for (int i = bands.size() - 1; top >= 0 && i >= 0; i--) {
			var band = bands.get(i);
			if (top > band.top()) break;
			if (top >= band.bottom()) top = band.bottom() - 1;
		}
		return top >= 0 && TerrainFace.owner(face.toLocal(new Cell(u, top, v))) == face ? top : -1;
	}
}
