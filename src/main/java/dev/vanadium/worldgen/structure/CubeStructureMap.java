package dev.vanadium.worldgen.structure;

import dev.vanadium.cube.SeamLayout;
import dev.vanadium.mixin.structure.SpreadingPlacementAccessor;
import dev.vanadium.worldgen.CubeBiomeMap;
import dev.vanadium.worldgen.CubeSettings;

import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.levelgen.structure.BuiltinStructures;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.StructureType;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;

/**
 * Which structures a seed is likely to have, without generating terrain, for the Customize screen. A structure counts
 * when a chunk of a face is a placement chunk of its set, as the generator works it out, and the surface biome there
 * is one that the structure allows. Terrain rules, such as the depth of water for a monument, are not checked, so a
 * structure here can still fail to generate. Strongholds are not candidates: every world has them, at
 * {@link #strongholdPositions}.
 */
public final class CubeStructureMap {
	private CubeStructureMap() {
	}

	/** The structure sets that a cube world can have, in the order of the registry. */
	public static List<Holder<StructureSet>> candidates(HolderLookup<StructureSet> sets, MultiNoiseBiomeSource biomes) {
		Set<Holder<Biome>> possible = biomes.possibleBiomes();
		return sets.listElements()
			.filter(set -> set.value().placement() instanceof RandomSpreadStructurePlacement)
			.filter(set -> set.value().structures().stream().anyMatch(entry -> entry.structure().value().biomes().stream().anyMatch(possible::contains)))
			.map(set -> (Holder<StructureSet>) set)
			.toList();
	}

	/**
	 * The keys of the candidate sets that the seed has. With {@code wanted}, the scan ends as soon as every wanted set
	 * is found, and the result holds no more than what the scan found until then. With a {@code verifier}, a place counts
	 * only when the generator makes a structure there.
	 *
	 * <p>Past {@link #SCAN_RADIUS} the scan does not reach, so with a {@code map} a set also counts when the rest of the
	 * cube gives it enough places in fitting biomes, see {@link #likelyBeyondScan}.
	 */
	public static Set<ResourceKey<StructureSet>> find(
		CubeBiomeMap.Sampler sampler,
		CubeSettings cube,
		HolderLookup<StructureSet> sets,
		MultiNoiseBiomeSource biomes,
		List<Holder<StructureSet>> candidates,
		@Nullable Set<ResourceKey<StructureSet>> wanted,
		@Nullable StructureVerifier verifier,
		@Nullable CubeBiomeMap map
	) {
		return find(sampler, cube, sets, biomes, candidates, wanted, verifier, map, () -> false);
	}

	public static Set<ResourceKey<StructureSet>> find(
		CubeBiomeMap.Sampler sampler, CubeSettings cube, HolderLookup<StructureSet> sets, MultiNoiseBiomeSource biomes,
		List<Holder<StructureSet>> candidates, @Nullable Set<ResourceKey<StructureSet>> wanted,
		@Nullable StructureVerifier verifier, @Nullable CubeBiomeMap map, BooleanSupplier stop
	) {
		Set<ResourceKey<StructureSet>> found = new HashSet<>();
		List<Holder<StructureSet>> open = candidates.stream().filter(set -> wanted == null || set.unwrapKey().map(wanted::contains).orElse(false)).toList();
		scan(sampler, cube, sets, biomes, open, verifier, (set, point) -> {
			set.unwrapKey().ifPresent(found::add);
			return true;
		}, stop);
		if (map != null && !stop.getAsBoolean()) {
			SeamLayout layout = SeamLayout.preview(cube);
			for (Holder<StructureSet> set : open) {
				if (set.unwrapKey().filter(found::contains).isEmpty() && likelyBeyondScan(set, layout, map)) {
					set.unwrapKey().ifPresent(found::add);
				}
			}
		}
		return found;
	}

	/** Places in fitting biomes that the part of the cube past the scan must give a set, so that missing it is rare. */
	private static final double EXPECTED_PLACES = 5.0;
	/** The share of the cave layers that a cave biome is taken to have. The map counts cave biomes but not their area. */
	private static final double CAVE_SHARE = 0.05;

	/**
	 * Whether a set almost surely has a structure on the part of the cube past the scan. Each spread cell of its
	 * placement holds one place, and a place counts with the share of the surface that has a fitting biome. With
	 * {@link #EXPECTED_PLACES} expected places, no place at all has a chance of less than 1%.
	 */
	private static boolean likelyBeyondScan(Holder<StructureSet> set, SeamLayout layout, CubeBiomeMap map) {
		if (layout.radius <= SCAN_RADIUS || !(set.value().placement() instanceof RandomSpreadStructurePlacement spread)) {
			return false;
		}
		double side = 2.0 * layout.radius;
		double scanned = 2.0 * SCAN_RADIUS;
		double cellBlocks = 16.0 * spread.spacing();
		double places = SeamLayout.FACES.length * (side * side - scanned * scanned) / (cellBlocks * cellBlocks) * ((SpreadingPlacementAccessor) spread).vanadium$frequency();
		int cells = 0;
		int fitting = 0;
		Map<Holder<Biome>, Boolean> fit = new HashMap<>();
		for (Holder<Biome>[] face : map.surface) {
			for (Holder<Biome> biome : face) {
				if (biome != null) {
					cells++;
					if (fit.computeIfAbsent(biome, b -> fits(set, List.of(b)))) {
						fitting++;
					}
				}
			}
		}
		double share = cells == 0 ? 0.0 : (double) fitting / cells;
		if (share == 0.0 && fits(set, caveOnly(List.copyOf(map.present)))) {
			share = CAVE_SHARE;
		}
		return places * share >= EXPECTED_PLACES;
	}

	/**
	 * The places of one structure set on the surface of the cube, as points of a cube with a radius of 1 and its center at
	 * the origin. Every place that {@link #find} would count is here.
	 */
	public static List<Vector3f> positions(
		CubeBiomeMap.Sampler sampler, CubeSettings cube, HolderLookup<StructureSet> sets, MultiNoiseBiomeSource biomes, Holder<StructureSet> set,
		@Nullable StructureVerifier verifier
	) {
		return positions(sampler, cube, sets, biomes, set, verifier, () -> false);
	}

	public static List<Vector3f> positions(
		CubeBiomeMap.Sampler sampler, CubeSettings cube, HolderLookup<StructureSet> sets, MultiNoiseBiomeSource biomes, Holder<StructureSet> set,
		@Nullable StructureVerifier verifier, BooleanSupplier stop
	) {
		List<Vector3f> points = new ArrayList<>();
		SeamLayout layout = SeamLayout.preview(cube);
		scan(sampler, cube, sets, biomes, List.of(set), verifier, (hit, point) -> {
			// The position is a block position of the level: the cube center is at the center height.
			points.add(new Vector3f(point[0], point[1] - layout.centerY, point[2]).div(layout.radius));
			return false;
		}, stop);
		return points;
	}

	/** The places of the strongholds, as {@link #positions} gives them. */
	public static List<Vector3f> strongholdPositions(CubeSettings cube, long seed) {
		SeamLayout layout = SeamLayout.preview(cube);
		List<Vector3f> points = new ArrayList<>();
		int[] point = new int[3];
		for (ChunkPos chunk : StrongholdPositions.positions(layout, seed)) {
			int x = chunk.getMiddleBlockX();
			layout.toCube(layout.faceIndexAt(x), x, layout.centerY + layout.radius, chunk.getMiddleBlockZ(), point);
			points.add(new Vector3f(point[0], point[1] - layout.centerY, point[2]).div(layout.radius));
		}
		return points;
	}

	/** True when every structure of the set is a jigsaw structure that moves onto its face from past the square. */
	private static boolean movesOntoFace(Holder<StructureSet> set) {
		return set.value().structures().stream().allMatch(entry -> entry.structure().value().type() == StructureType.JIGSAW && !entry.structure().is(BuiltinStructures.ANCIENT_CITY));
	}

	private static boolean fits(Holder<StructureSet> set, List<Holder<Biome>> biomes) {
		return set.value().structures().stream().anyMatch(entry -> biomes.stream().anyMatch(biome -> entry.structure().value().biomes().contains(biome)));
	}

	private static List<Holder<Biome>> caveOnly(List<Holder<Biome>> biomes) {
		return biomes.stream().filter(biome -> biome.is(Biomes.DEEP_DARK) || biome.is(Biomes.LUSH_CAVES) || biome.is(Biomes.DRIPSTONE_CAVES)).toList();
	}

	/**
	 * Half the width of the square in the middle of each face that the search scans: the whole face of the Huge cube. A
	 * larger face has billions of chunks, and every structure of a fitting biome shows up somewhere on it anyway.
	 */
	private static final int SCAN_RADIUS = 1024;

	/** Called for a chunk where a set can place a structure. Returns true when the set needs no more chunks. */
	private interface Hit {
		boolean accept(Holder<StructureSet> set, int[] cubePoint);
	}

	private static void scan(
		CubeBiomeMap.Sampler sampler, CubeSettings cube, HolderLookup<StructureSet> sets, MultiNoiseBiomeSource biomes,
		List<Holder<StructureSet>> open, @Nullable StructureVerifier verifier, Hit hit
	) {
		scan(sampler, cube, sets, biomes, open, verifier, hit, () -> false);
	}

	private static void scan(
		CubeBiomeMap.Sampler sampler, CubeSettings cube, HolderLookup<StructureSet> sets, MultiNoiseBiomeSource biomes,
		List<Holder<StructureSet>> open, @Nullable StructureVerifier verifier, Hit hit, BooleanSupplier stop
	) {
		ChunkGeneratorStructureState state = ChunkGeneratorStructureState.createForNormal(sampler.randomState(), sampler.seed(), ChunkPos.ZERO, biomes, sets);
		SeamLayout layout = SeamLayout.preview(cube);
		StructureMargins.register(state, layout);
		SeamLayout.withActive(layout, () -> {
			scan(sampler, layout, state, open, verifier, hit, stop);
			return null;
		});
	}

	private static void scan(
		CubeBiomeMap.Sampler sampler, SeamLayout layout, ChunkGeneratorStructureState state, List<Holder<StructureSet>> open,
		@Nullable StructureVerifier verifier, Hit hit, BooleanSupplier stop
	) {
		Set<Holder<StructureSet>> remaining = new HashSet<>(open);
		int r = Math.min(layout.radius, SCAN_RADIUS);
		// A jigsaw structure placed past the square moves onto it (see StructureMixin), so the scan reaches that far
		// past the square when it covers the whole face.
		int reach = r == layout.radius ? StructureMargins.MAX_INWARD * 16 : 0;
		Set<Holder<StructureSet>> movers = new HashSet<>();
		open.stream().filter(CubeStructureMap::movesOntoFace).forEach(movers::add);
		int[] cube3 = new int[3];
		for (int face = 0; face < SeamLayout.FACES.length && !remaining.isEmpty(); face++) {
			int center = layout.offsetX(face);
			for (int chunkX = Math.floorDiv(center - r - reach, 16); chunkX <= Math.floorDiv(center + r + reach, 16); chunkX++) {
				if (stop.getAsBoolean()) return;
				for (int chunkZ = Math.floorDiv(-r - reach, 16); chunkZ <= Math.floorDiv(r + reach, 16); chunkZ++) {
					// Where a jigsaw structure starts: the corner of the chunk with the lowest x and z.
					int x = chunkX * 16;
					int z = chunkZ * 16;
					boolean past = Math.abs(x - center) > r || Math.abs(z) > r;
					if (past && (Math.abs(x - center) > r + reach || Math.abs(z) > r + reach || layout.faceIndexAt(x + 8) != face)) {
						continue;
					}
					Holder<Biome> biome = null;
					for (Holder<StructureSet> set : remaining.toArray(new Holder[0])) {
						if (past && !movers.contains(set) || !set.value().placement().isStructureChunk(state, chunkX, chunkZ)) {
							continue;
						}
						if (biome == null) {
							layout.toCube(face, Math.clamp(x, center - r, center + r), layout.centerY + layout.radius, Math.clamp(z, -r, r), cube3);
							biome = sampler.surfaceBiomeAt(cube3[0], cube3[1], cube3[2]);
						}
						Holder<Biome> here = biome;
						// A structure of a cave biome, such as an ancient city, has no surface biome that fits it. Only the cave
						// biomes count: the ground under most spots has the same plain biome as the surface, which would let
						// every structure of that biome pass where the surface biome does not fit.
						if ((fits(set, List.of(here)) || fits(set, caveOnly(sampler.caveBiomesBelow(cube3, SeamLayout.FACES[face].getUnitVec3i()))))
							&& (verifier == null || verifier.generates(set, chunkX, chunkZ)) && hit.accept(set, cube3)) {
							remaining.remove(set);
						}
					}
				}
			}
		}
	}
}
