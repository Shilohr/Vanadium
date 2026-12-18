package dev.vanadium.terrain;

import java.util.Objects;

/**
 * A voxel's identity, independent of runtime dimensions and page placement. The terrain identity
 * names an immutable material lattice; a body's surface and Nether have different identities.
 * Cell (0,0,0) is centred on that lattice's origin, as in CelestialWorld.local.
 */
public record TerrainAddress(String terrain, Cell cell) {
	public TerrainAddress {
		if (terrain == null || !terrain.matches("[a-z][a-z0-9_./:-]{0,191}"))
			throw new IllegalArgumentException("Invalid terrain identity");
		Objects.requireNonNull(cell);
	}

	/** Never pack a body-local cell into BlockPos.asLong(): its Y field has only twelve bits. */
	public record Cell(long x, long y, long z) {
		public Cell {
			// Signed axis permutations need a representable opposite coordinate.
			if (x == Long.MIN_VALUE || y == Long.MIN_VALUE || z == Long.MIN_VALUE)
				throw new IllegalArgumentException("Unrepresentable opposite coordinate");
		}

		public Cell offset(long dx, long dy, long dz) {
			return new Cell(Math.addExact(x, dx), Math.addExact(y, dy), Math.addExact(z, dz));
		}
	}
}
