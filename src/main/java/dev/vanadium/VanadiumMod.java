package dev.vanadium;

import dev.vanadium.core.CoreBlocks;
import dev.vanadium.core.CoreCavern;
import dev.vanadium.cube.CubePlanetMath;
import dev.vanadium.gravity.GravityLock;
import dev.vanadium.loot.ExtraItemSources;
import dev.vanadium.network.CubeNetworking;
import dev.vanadium.seam.SeamCrossing;
import dev.vanadium.seam.SeamLight;
import dev.vanadium.seam.SeamTrackingView;
import dev.vanadium.worldgen.CubePregen;
import net.fabricmc.fabric.api.biome.v1.BiomeModifications;
import net.fabricmc.fabric.api.biome.v1.BiomeSelectors;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.api.ModInitializer;
import net.minecraft.core.Registry;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.presets.WorldPreset;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class VanadiumMod implements ModInitializer {
	public static final String MOD_ID = "vanadium_worlds";
	private static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	public static final ResourceKey<WorldPreset> CUBE_PRESET = ResourceKey.create(
		Registries.WORLD_PRESET,
		Identifier.fromNamespaceAndPath(MOD_ID, "cube")
	);

	public static final ResourceKey<DimensionType> CUBE_OVERWORLD_TYPE = ResourceKey.create(
		Registries.DIMENSION_TYPE,
		Identifier.fromNamespaceAndPath(MOD_ID, "cube_overworld")
	);

	/** The type of a cube overworld whose column reaches down to {@code minY}, see {@link CubePlanetMath#columnMinY}. */
	public static ResourceKey<DimensionType> cubeOverworldType(int minY) {
		return minY == CubePlanetMath.COLUMN_MIN_Y
			? CUBE_OVERWORLD_TYPE
			: ResourceKey.create(Registries.DIMENSION_TYPE, Identifier.fromNamespaceAndPath(MOD_ID, "cube_overworld_" + -minY));
	}

	public static boolean isCubeOverworld(Holder<DimensionType> type) {
		return type.unwrapKey().filter(key -> key.identifier().getNamespace().equals(MOD_ID) && key.identifier().getPath().startsWith("cube_overworld")).isPresent();
	}

	/** Noise settings that make a vanilla noise generator store the cube as six face regions joined by seams. */
	public static final ResourceKey<NoiseGeneratorSettings> SEAM_SETTINGS = ResourceKey.create(
		Registries.NOISE_SETTINGS,
		Identifier.fromNamespaceAndPath(MOD_ID, "seam")
	);

	/** The vanilla Nether on the faces of a small core, see {@code SeamLayout#nether}. */
	public static final ResourceKey<NoiseGeneratorSettings> NETHER_SEAM_SETTINGS = ResourceKey.create(
		Registries.NOISE_SETTINGS,
		Identifier.fromNamespaceAndPath(MOD_ID, "seam_nether")
	);

	/** Keeps seam chunks loaded. It expires unless {@link SeamTrackingView#refreshTickets} runs again within its timeout. */
	public static final TicketType SEAM_TICKET = new TicketType(3L * SeamTrackingView.REFRESH_TICKS, TicketType.FLAG_LOADING);
	/** Runs entities and block ticks in the seam chunks within simulation distance, refreshed like {@link #SEAM_TICKET}. */
	public static final TicketType SEAM_SIMULATION_TICKET = new TicketType(
		3L * SeamTrackingView.REFRESH_TICKS, TicketType.FLAG_LOADING | TicketType.FLAG_SIMULATION
	);
	/** A remnant needs the full original chunk until its frozen snapshot is written, without starting simulation. */
	public static final TicketType INHERITANCE_TICKET = new TicketType(TicketType.NO_TIMEOUT, TicketType.FLAG_LOADING);
	/** Shared by the connections reading this canonical column. The last reader releases it. */
	public static final TicketType TERRAIN_VIEW_TICKET = new TicketType(TicketType.NO_TIMEOUT, TicketType.FLAG_LOADING);

	/** Added to every biome. The feature acts only in the overworld cube. */
	public static final ResourceKey<PlacedFeature> CORE_CAVERN = ResourceKey.create(
		Registries.PLACED_FEATURE,
		Identifier.fromNamespaceAndPath(MOD_ID, "core_cavern")
	);

	@Override
	public void onInitialize() {
		Registry.register(BuiltInRegistries.CHUNK_GENERATOR, Identifier.fromNamespaceAndPath(MOD_ID, "moon"), dev.vanadium.space.LunarChunkGenerator.CODEC);
		Registry.register(BuiltInRegistries.CHUNK_GENERATOR, Identifier.fromNamespaceAndPath(MOD_ID, "body"), dev.vanadium.space.BodyChunkGenerator.CODEC);
		Registry.register(BuiltInRegistries.STRUCTURE_PIECE, Identifier.fromNamespaceAndPath(MOD_ID, "inherited_piece"),
			dev.vanadium.space.InheritedStructurePiece.TYPE);
		ServerTickEvents.END_SERVER_TICK.register(dev.vanadium.terrain.TerrainStorage::finishMovement);
		dev.vanadium.space.SolarWorld.register();
		Registry.register(BuiltInRegistries.TICKET_TYPE, Identifier.fromNamespaceAndPath(MOD_ID, "seam"), SEAM_TICKET);
		Registry.register(BuiltInRegistries.TICKET_TYPE, Identifier.fromNamespaceAndPath(MOD_ID, "seam_simulation"), SEAM_SIMULATION_TICKET);
		Registry.register(BuiltInRegistries.TICKET_TYPE, Identifier.fromNamespaceAndPath(MOD_ID, "pregen"), CubePregen.TICKET);
		Registry.register(BuiltInRegistries.TICKET_TYPE, Identifier.fromNamespaceAndPath(MOD_ID, "inheritance"), INHERITANCE_TICKET);
		Registry.register(BuiltInRegistries.TICKET_TYPE, Identifier.fromNamespaceAndPath(MOD_ID, "terrain_view"), TERRAIN_VIEW_TICKET);
		Registry.register(BuiltInRegistries.FEATURE_TYPE, Identifier.fromNamespaceAndPath(MOD_ID, "core_cavern"), CoreCavern.CODEC);
		CoreBlocks.register();
		BiomeModifications.addFeature(BiomeSelectors.all(), GenerationStep.Decoration.RAW_GENERATION, CORE_CAVERN);
		ExtraItemSources.register();
		GravityLock.register();
		dev.vanadium.migration.LegacyRegistries.initialize();
		CubeNetworking.register();
		dev.vanadium.space.CelestialWorld.registerCommands();
		ServerChunkEvents.CHUNK_LOAD.register((level, chunk, generated) -> SeamLight.onChunkLoad(level, chunk));
		ServerChunkEvents.CHUNK_LOAD.register((level, chunk, generated) -> dev.vanadium.terrain.TerrainSky.loaded(level, chunk));
		ServerTickEvents.END_SERVER_TICK.register(dev.vanadium.terrain.TerrainSky::reconcile);
		ServerTickEvents.END_LEVEL_TICK.register(level -> {
			SeamCrossing.tickLevel(level);
			if (level.getGameTime() % SeamTrackingView.REFRESH_TICKS == 0) {
				SeamTrackingView.refreshTickets(level);
			}
		});
	}
}
