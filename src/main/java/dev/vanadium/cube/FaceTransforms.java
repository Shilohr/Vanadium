package dev.vanadium.cube;

import com.mojang.math.OctahedralGroup;
import java.util.Arrays;
import net.minecraft.core.Direction;
import org.joml.Vector3i;

/** Axis transforms shared by all cubes. Only the translation between face origins depends on a layout. */
final class FaceTransforms {
	private static final int COUNT = SeamLayout.FACES.length + 1;
	private static final int[][] TO_CUBE = new int[COUNT][];
	private static final int[][][] BETWEEN = new int[COUNT][COUNT][];
	private static final OctahedralGroup[][] BLOCK_ROTATIONS = new OctahedralGroup[COUNT][COUNT];

	static {
		for (int i = 0; i < COUNT; i++) TO_CUBE[i] = basis(i == SeamLayout.SPACE ? Direction.UP : SeamLayout.FACES[i]);
		for (int from = 0; from < COUNT; from++) {
			for (int to = 0; to < COUNT; to++) BETWEEN[from][to] = changeBasis(TO_CUBE[from], TO_CUBE[to]);
		}
	}

	private FaceTransforms() {}

	static int[] toCube(int face) { return TO_CUBE[face]; }
	static int[] between(int from, int to) { return BETWEEN[from][to]; }

	/** Row-major rotation that turns the UP face onto the named face. */
	private static int[] basis(Direction face) {
		return switch (face) {
			case UP -> new int[] {1, 0, 0, 0, 1, 0, 0, 0, 1};
			case DOWN -> new int[] {-1, 0, 0, 0, -1, 0, 0, 0, 1};
			case SOUTH -> new int[] {1, 0, 0, 0, 0, -1, 0, 1, 0};
			case NORTH -> new int[] {1, 0, 0, 0, 0, 1, 0, -1, 0};
			case EAST -> new int[] {0, 1, 0, -1, 0, 0, 0, 0, 1};
			case WEST -> new int[] {0, -1, 0, 1, 0, 0, 0, 0, 1};
		};
	}

	private static int[] changeBasis(int[] from, int[] to) {
		int[] rotation = new int[9];
		for (int i = 0; i < 3; i++) {
			for (int j = 0; j < 3; j++) {
				for (int k = 0; k < 3; k++) rotation[i * 3 + j] += to[k * 3 + i] * from[k * 3 + j];
			}
		}
		return rotation;
	}

	static int[][][] motions(SeamLayout layout) {
		int[][][] motions = new int[COUNT][COUNT][];
		int[][] origins = new int[COUNT][];
		for (int face = 0; face < COUNT; face++) origins[face] = new int[]{layout.offsetX(face), layout.centerY, 0};
		for (int from = 0; from < COUNT; from++) {
			for (int to = 0; to < COUNT; to++) {
				int[] m = Arrays.copyOf(between(from, to), 12);
				for (int i = 0; i < 3; i++) {
					int row = 3 * i;
					int t = origins[to][i] - m[row] * origins[from][0] - m[row + 1] * origins[from][1];
					// A negated block axis maps [s, s+1) from its far edge.
					m[9 + i] = m[row] + m[row + 1] + m[row + 2] < 0 ? t + 1 : t;
				}
				motions[from][to] = m;
			}
		}
		return motions;
	}

	static OctahedralGroup blockRotation(int from, int to) {
		var cached = BLOCK_ROTATIONS[from][to];
		if (cached != null) return cached;
		int[] m = between(from, to);
		for (OctahedralGroup group : OctahedralGroup.values()) {
			Vector3i x = group.rotate(new Vector3i(1, 0, 0));
			Vector3i y = group.rotate(new Vector3i(0, 1, 0));
			Vector3i z = group.rotate(new Vector3i(0, 0, 1));
			if (x.x == m[0] && x.y == m[3] && x.z == m[6] && y.x == m[1] && y.y == m[4] && y.z == m[7] && z.x == m[2] && z.y == m[5] && z.z == m[8]) {
				BLOCK_ROTATIONS[from][to] = group;
				return group;
			}
		}
		throw new IllegalStateException("The face motion is not a block rotation");
	}
}
