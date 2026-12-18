package dev.vanadium.terrain;

import dev.vanadium.cube.SeamLayout;
import dev.vanadium.terrain.TerrainAddress.Cell;
import net.minecraft.core.BlockPos;

/**
 * Captured legacy addressing facts. In particular, centerY and spacing come from the saved
 * generator's actual layout, not the current physical radius of a merger remnant.
 * Decoding an alias preserves its provenance; a converter must reconcile conflicting aliases.
 */
public record LegacyTerrainLayout(String terrain, int centerY, int spacing, boolean space) {
	private static final TerrainFace[] FACES = TerrainFace.values();

	public LegacyTerrainLayout {
		new TerrainAddress(terrain, new Cell(0, 0, 0));
		if (spacing <= 0 || spacing % 32 != 0)
			throw new IllegalArgumentException("Invalid legacy face spacing");
	}

	public static LegacyTerrainLayout capture(String terrain, SeamLayout layout) {
		return new LegacyTerrainLayout(terrain, layout.centerY, layout.spacing, layout.hasSpace());
	}

	/** A gap is an error to inventory, never a position silently clamped onto a face. */
	public int region(BlockPos pos) {
		int region = regionAt(pos);
		if (region < 0) throw new IllegalArgumentException("Legacy position has no terrain region: " + pos);
		return region;
	}

	public int regionAt(BlockPos pos) {
		long x = pos.getX(), z = pos.getZ();
		long face = Math.floorDiv(x + spacing / 2L, spacing);
		if (face >= 0 && face < FACES.length && Math.abs(z) < spacing / 2L) return (int) face;
		if (space && Math.abs(x - SeamLayout.SPACE_X) < SeamLayout.SPACE_HALF && Math.abs(z) < SeamLayout.SPACE_HALF)
			return SeamLayout.SPACE;
		return -1;
	}

	public TerrainAddress decode(BlockPos pos) {
		int region = region(pos);
		var face = region == SeamLayout.SPACE ? TerrainFace.UP : FACES[region];
		return new TerrainAddress(terrain, face.toLocal(new Cell(pos.getX() - offset(region), (long) pos.getY() - centerY, pos.getZ())));
	}

	/** Encode in the specified original region, including a noncanonical face or a space-region alias. */
	public BlockPos encode(int region, TerrainAddress address) {
		if (!terrain.equals(address.terrain())) throw new IllegalArgumentException("Different terrain lattice");
		if (region < 0 || region > SeamLayout.SPACE || region == SeamLayout.SPACE && !space)
			throw new IllegalArgumentException("Invalid legacy region");
		var face = region == SeamLayout.SPACE ? TerrainFace.UP : FACES[region];
		var p = face.fromLocal(address.cell());
		return new BlockPos(Math.toIntExact(Math.addExact(p.x(), offset(region))),
			Math.toIntExact(Math.addExact(p.y(), centerY)), Math.toIntExact(p.z()));
	}

	public TerrainFrame frame(int region) {
		if (region < 0 || region > SeamLayout.SPACE || region == SeamLayout.SPACE && !space)
			throw new IllegalArgumentException("Invalid legacy region");
		return new TerrainFrame(region == SeamLayout.SPACE ? TerrainFace.UP : FACES[region], new Cell(0, 0, 0),
			new BlockPos(Math.toIntExact(offset(region)), centerY, 0));
	}

	private long offset(int region) {
		return region == SeamLayout.SPACE ? SeamLayout.SPACE_X : (long) region * spacing;
	}
}
