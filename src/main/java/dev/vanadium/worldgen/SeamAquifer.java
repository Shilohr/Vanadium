package dev.vanadium.worldgen;

import dev.vanadium.core.CoreCavern;
import dev.vanadium.cube.SeamLayout;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.synth.SimplexNoise;
import org.jspecify.annotations.Nullable;

/** The same shoreline must be visible to the height scan and to the subsequent terrain fill. */
public record SeamAquifer(Aquifer delegate, Sea picker, boolean column) implements Aquifer {
	private static final int SEA_BARRIER_RANGE = 24;

	private static final int SEA_SURFACE_DEPTH = 8;

	/** The width of an aquifer cell along the face. */
	private static final int AQUIFER_CELL_WIDTH = 16;

	public record Sea(SeamLayout layout, int seaLevel, BlockState fluid, FluidPicker picker) implements FluidPicker {
		@Override
		public FluidStatus computeFluid(int x, int y, int z) {
			Aquifer.FluidStatus status = picker.computeFluid(x, y, z);
			if (status.fluidType().is(Blocks.LAVA)) {
				if (layout.nether) {
					return status;
				}
				if (inLavaSea(layout, x, y, z)) {
					return new Aquifer.FluidStatus(layout.centerY + layout.innerBedrockRadius + CoreCavern.BEDROCK_TOP + CoreCavern.LAVA_SEA_HEIGHT + 1, status.fluidType());
				}
			}
			return new Aquifer.FluidStatus(layout.seaLevelAt(x, z, seaLevel), fluid);
		}
	}

	@Override
	public boolean shouldScheduleFluidUpdate() {
		return delegate.shouldScheduleFluidUpdate();
	}

	/** The edge of the lava sea wanders this far in and out along the face. */
	private static final float LAVA_SHORE_WOBBLE = 12.0F;

	/** Blocks along the face per turn of the shore wobble. */
	private static final float LAVA_SHORE_WAVELENGTH = 96.0F;

	/** The bank under the lava climbs from the floor to over the lava over this many blocks. */
	private static final float LAVA_SHORE_RAMP_IN = 16.0F;

	/** Past the shore, the bank goes down to the floor again over this many blocks, short of the edge of the cube. */
	private static final float LAVA_SHORE_RAMP_OUT = 20.0F;

	private static final SimplexNoise LAVA_SHORE_NOISE = new SimplexNoise(RandomSource.create(0x1A7A5EAL));

	/**
	 * True for the cube position of a storage position that lies over the face of the bedrock cube up to
	 * {@link CoreCavern#LAVA_SEA_HEIGHT}, inside the shore, see {@link #pastShore}.
	 */
	private static boolean inLavaSea(SeamLayout layout, int x, int y, int z) {
		int[] cube = new int[3];
		layout.toCube(layout.faceIndexAt(x), x, y, z, cube);
		int half = layout.innerBedrockRadius + CoreCavern.BEDROCK_TOP;
		return top(cube, layout.centerY) - half <= CoreCavern.LAVA_SEA_HEIGHT && pastShore(cube, layout.centerY, half) <= 0.0F;
	}

	/** The distance of a cube position from the center along its largest axis. */
	private static int top(int[] cube, int centerY) {
		return Math.max(Math.abs(cube[0]), Math.max(Math.abs(cube[1] - centerY), Math.abs(cube[2])));
	}

	/**
	 * How far a cube position lies past the shore of the lava sea, toward the nearest edge of the face of the bedrock
	 * cube. The nearest edge is across the larger of the two cube axes that are not the face axis. The shore lies about
	 * {@link CoreCavern#LAVA_SEA_EDGE_MARGIN} in from the edges and wanders, so that it does not run as a straight line across an
	 * open cave of a large cube. The wobble reads the position on the bedrock cube, so two faces that see one position
	 * agree, and the height above the floor does not tilt the shore.
	 */
	private static float pastShore(int[] cube, int centerY, int half) {
		int a = Math.abs(cube[0]);
		int b = Math.abs(cube[1] - centerY);
		int c = Math.abs(cube[2]);
		int top = Math.max(a, Math.max(b, c));
		int across = a + b + c - top - Math.min(a, Math.min(b, c));
		double k = (double) half / Math.max(1, top) / LAVA_SHORE_WAVELENGTH;
		float wobble = LAVA_SHORE_NOISE.get(cube[0] * k, (cube[1] - centerY) * k, cube[2] * k) * LAVA_SHORE_WOBBLE;
		return across - (half - CoreCavern.LAVA_SEA_EDGE_MARGIN) + wobble;
	}

	/**
	 * The lava sea is decided once per aquifer cell, so it stopped on the cell lines near its edge, as straight walls of
	 * lava with no bank in front of them. A bank of stone now rises under the lava to over its surface at the shore and
	 * goes down again behind it, where open caves reach the floor of the core. Lava of a cell that reaches past the
	 * shore turns to air. Returns null for the bank, air for cut lava, or the state of the aquifer.
	 */
	private static @Nullable BlockState lavaShore(SeamLayout layout, int x, int y, int z, @Nullable BlockState state) {
		int half = layout.innerBedrockRadius + CoreCavern.BEDROCK_TOP;
		// The face axis of the storage frame is Y, so a block higher than this lies over the band in every frame.
		if (y - layout.centerY > half + CoreCavern.LAVA_SEA_HEIGHT + 1 || half <= CoreCavern.LAVA_SEA_EDGE_MARGIN) {
			return state;
		}
		int[] cube = new int[3];
		layout.toCube(layout.faceIndexAt(x), x, y, z, cube);
		int height = top(cube, layout.centerY) - half;
		if (height < 1 || height > CoreCavern.LAVA_SEA_HEIGHT + 1) {
			return state;
		}
		float past = pastShore(cube, layout.centerY, half);
		float crest = CoreCavern.LAVA_SEA_HEIGHT + 1;
		float bank = past <= 0.0F ? crest * (1.0F + past / LAVA_SHORE_RAMP_IN) : crest * (1.0F - past / LAVA_SHORE_RAMP_OUT);
		if (height <= bank) {
			return null;
		}
		return past > 0.0F && state != null && state.is(Blocks.LAVA) ? Blocks.AIR.defaultBlockState() : state;
	}

	/**
	 * Where the sea bends over a rounded edge, its level drops from column to column, but the aquifer takes the level
	 * once per aquifer cell. The sea was then flat over each cell, with cliffs of water and pockets of air between
	 * cells, and the ice of a cold sea showed them as broken shelves. It also built a stone barrier between the water
	 * of one cell and the air of the next, which stood as a ridge in the open sea. In the rounded band, the open space
	 * near the sea surface takes the sea of its own column. A barrier near the sea also turns to sea up to one aquifer
	 * cell in from the band: a cell centered past the edge has no sea, and with a small rounding its barrier stood on
	 * the face, short of the band, as strips of land along the diagonal.
	 */
	@Override
	public @Nullable BlockState computeSubstance(int x, int y, int z, double density) {
		SeamLayout layout = picker.layout();
		// A structure asks for a single column. Past its wedge the adjacent face would look like a wall.
		if (column && !layout.insideWedge(x, y, z)) return Blocks.AIR.defaultBlockState();
		BlockState state = delegate.computeSubstance(x, y, z, density);
		if (column || density > 0.0) {
			return state;
		}
		if (!layout.nether) {
			BlockState shore = lavaShore(layout, x, y, z, state);
			if (shore != state) {
				return shore;
			}
		}
		if (state != null && state.is(Blocks.LAVA)) {
			return state;
		}
		if (state == null) {
			if (!layout.nearEdge(x, z, layout.edgeRounding() + AQUIFER_CELL_WIDTH)) {
				return state;
			}
			Aquifer.FluidStatus sea = picker.computeFluid(x, y, z);
			return Math.abs(y - sea.fluidLevel()) <= SEA_BARRIER_RANGE ? sea.at(y) : state;
		}
		// The aquifer cell at the edge reaches one cell in from the band, and its low level left air under the sea there.
		if (!layout.nearEdge(x, z, layout.edgeRounding() + AQUIFER_CELL_WIDTH)) {
			return state;
		}
		Aquifer.FluidStatus sea = picker.computeFluid(x, y, z);
		// Above the flat sea level and deeper than the surface layer, the aquifer keeps its own water and dry caves.
		return y >= sea.fluidLevel() - SEA_SURFACE_DEPTH && y < picker.seaLevel() ? sea.at(y) : state;
	}
}
