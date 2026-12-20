package dev.vanadium.client.gui;

import dev.vanadium.worldgen.FlatLayers;
import com.mojang.logging.LogUtils;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dev.vanadium.VanadiumMod;
import dev.vanadium.cube.CubePlanetMath;
import dev.vanadium.cube.SeamLayout;
import dev.vanadium.worldgen.CubeBiomeMap;
import dev.vanadium.worldgen.CubeClimate;
import dev.vanadium.worldgen.CubeSettings;
import dev.vanadium.worldgen.CubePregen;
import dev.vanadium.space.simulation.SystemDefinition;
import dev.vanadium.worldgen.structure.CubeStructureMap;
import dev.vanadium.worldgen.structure.StructureVerifier;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.gui.screens.worldselection.WorldCreationContext;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.Mth;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.WorldDimensions;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.structure.BuiltinStructureSets;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.synth.NormalNoise;
import org.joml.Vector3f;
import org.slf4j.Logger;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;

/** One creation workspace: terrain, seed search and initial solar conditions share an atomic completion and history. */
public class CustomizeVanadiumScreen extends SolarSystemScreen {
	private static final Logger LOGGER = LogUtils.getLogger();
	/** Cells along each face edge for the preview, and for the quick test of each seed in a search. */
	private static final int PREVIEW_CELLS = 64;
	private static final int SEARCH_CELLS = 24;
	/** The climate sliders move in steps of this many hundredths of the climate range. */
	private static final int CLIMATE_STEP = 5;
	/** Searches pick seeds below this, so that they fit in the seed box: at most 7 digits. */
	private static final int SEARCH_SEED_BOUND = 10_000_000;
	private static final int HISTORY_SIZE = 50;
	/** A search leaves two cores to the game, and no more than 8 threads work on it. */
	private static final int SEARCH_THREADS = Math.max(1, Math.min(8, Runtime.getRuntime().availableProcessors() - 2));
	/** A rate shows after this many seeds, before that it is noise. */
	private static final int MIN_RATE_SAMPLES = 20;
	/** A typed seed loads after this many ticks without a key. */
	private static final int TYPING_PAUSE_TICKS = 20;
	private static final Identifier COMPASS_ICON = Identifier.withDefaultNamespace("textures/item/compass_16.png");
	private static final Identifier PICKAXE_ICON = Identifier.withDefaultNamespace("textures/item/iron_pickaxe.png");
	private static final Identifier FLAT_PICKAXE_ICON = Identifier.withDefaultNamespace("textures/item/golden_pickaxe.png");

	static final List<Preset> PRESETS = List.of(
		Preset.of("none", Items.BARRIER, List.of(), List.of()),
		Preset.faces("six_realms", Items.GRASS_BLOCK, CubeSettings.ClimateMode.EVEN, Map.of(
			Direction.UP, List.of("plains", "sunflower_plains", "meadow"),
			Direction.DOWN, List.of("dark_forest", "pale_garden"),
			Direction.NORTH, List.of("snowy_plains", "ice_spikes", "frozen_peaks"),
			Direction.SOUTH, List.of("desert", "badlands"),
			Direction.EAST, List.of("jungle", "bamboo_jungle"),
			Direction.WEST, List.of("cherry_grove", "flower_forest")
		)),
		Preset.faces("fire_and_ice", Items.MAGMA_BLOCK, CubeSettings.ClimateMode.EVEN, Map.of(
			Direction.UP, List.of("desert", "badlands", "savanna"),
			Direction.NORTH, List.of("desert", "badlands", "savanna"),
			Direction.EAST, List.of("desert", "badlands", "savanna"),
			Direction.DOWN, List.of("snowy_plains", "ice_spikes", "snowy_taiga"),
			Direction.SOUTH, List.of("snowy_plains", "ice_spikes", "snowy_taiga"),
			Direction.WEST, List.of("snowy_plains", "ice_spikes", "snowy_taiga")
		)),
		Preset.land("ocean_world", Items.TROPICAL_FISH, CubeSettings.MIN_CLIMATE_SHIFT),
		Preset.land("archipelago", Items.OAK_BOAT, -60),
		Preset.faces("polar_planet", Items.BLUE_ICE, CubeSettings.ClimateMode.POLES, Map.of()),
		Preset.of("wonderland", Items.CHERRY_SAPLING, List.of("cherry_grove", "flower_forest", "sunflower_plains", "meadow"), List.of()),
		Preset.of("mushroom_island", Items.RED_MUSHROOM_BLOCK, List.of("mushroom_fields"), List.of()),
		Preset.of("haunted_woods", Items.PALE_OAK_SAPLING, List.of("dark_forest", "pale_garden", "swamp"), List.of()),
		Preset.of("giant_trees", Items.SPRUCE_LOG, List.of("old_growth_pine_taiga", "old_growth_spruce_taiga", "old_growth_birch_forest", "bamboo_jungle"), List.of()),
		Preset.planet("desert_planet", Items.SAND, 60, -50, List.of("desert")),
		Preset.planet("frozen_planet", Items.PACKED_ICE, -70, 0, List.of("snowy_plains", "snowy_taiga", "ice_spikes", "frozen_peaks")),
		Preset.planet("jungle_planet", Items.JUNGLE_SAPLING, 40, 70, List.of("jungle", "bamboo_jungle", "sparse_jungle")),
		Preset.planet("swamp_planet", Items.LILY_PAD, 0, 80, List.of("swamp", "mangrove_swamp")),
		Preset.planet("badlands_planet", Items.RED_SAND, 70, -40, List.of("badlands", "eroded_badlands", "wooded_badlands")),
		Preset.planet("savanna_planet", Items.ACACIA_SAPLING, 40, -20, List.of("savanna", "savanna_plateau", "windswept_savanna")),
		Preset.of("mountains", Items.STONE, List.of("jagged_peaks", "stony_peaks", "snowy_slopes", "windswept_hills", "grove"), List.of()),
		Preset.of("caves", Items.POINTED_DRIPSTONE, List.of("lush_caves", "dripstone_caves", "deep_dark", "sulfur_caves"), List.of()),
		Preset.of("every_climate", Items.COMPASS, List.of("desert", "jungle", "snowy_plains", "savanna", "taiga"), List.of()),
		Preset.of("structure_hunter", Items.BELL, List.of(), List.of("villages", "pillager_outposts", "woodland_mansions", "ocean_monuments", "ancient_cities")),
		Preset.of("temple_tour", Items.CHISELED_SANDSTONE, List.of(), List.of("desert_pyramids", "jungle_temples", "igloos", "swamp_huts")),
		Preset.of("treasure_hunter", Items.CHEST, List.of(), List.of("buried_treasures", "shipwrecks", "ocean_ruins", "trail_ruins", "ruined_portals"))
	);

	private final CreateWorldScreen parent;
	private final HolderGetter<NormalNoise> noises;
	private final HolderLookup<StructureSet> structureSets;
	private final NoiseGeneratorSettings noiseSettings;
	private final Holder<NoiseGeneratorSettings> noiseSettingsHolder;
	private final RegistryAccess registries;
	private final LevelHeightAccessor heights;
	/** The templates for the generator check, made when the first check needs them. */
	private @Nullable StructureTemplateManager templates;
	/** Vanilla's template palette caches are mutable and must not be read by two structure checks at once. */
	private final Object structureLock = new Object();
	private final MultiNoiseBiomeSource biomeSource;
	private final List<Holder<StructureSet>> structureCandidates;
	private final Set<Holder<Biome>> requiredBiomes = new HashSet<>();
	private final Set<ResourceKey<StructureSet>> requiredStructures = new HashSet<>();
	/** Each sampling or search gets the next number. A task stops when the number moves on. */
	private final AtomicInteger task = new AtomicInteger();
	private int samplingTask = -1;
	private long samplingSeed;
	private @Nullable CubeSettings samplingSettings;
	private @Nullable CubeSettings inputSettings;
	private @Nullable String samplingFailure;
	/** The seeds that the screen showed, oldest first, as the player typed them. {@link #historyAt} is the one that shows now. */
	private List<String> history = new ArrayList<>();
	private int historyAt;
	/** The solar selection may be a moon, or change before the widgets are rebound. */
	private String activeWorld = "home";
	private SolarEditorState.WorldKey activeKey;
	/** A removed world's preview and history live only as long as its undo/redo snapshots. */
	private final Map<SolarEditorState.WorldKey, WorldView> views = new WeakHashMap<>();
	private @Nullable Button worldSelector;
	private record WorldView(WorldDraft draft, List<String> history, int at, Direction face, @Nullable Preset preset,
			@Nullable Holder<Biome> highlight, @Nullable ResourceKey<StructureSet> pin, @Nullable Found found,
			@Nullable SearchStats stats, @Nullable Component outcome, String biomes, String structures, String faces) {}

	private CubeSettings settings;
	private long seed;
	private String seedText;
	private Button climateButton;
	private ClimateSlider temperatureSlider;
	private ClimateSlider humiditySlider;
	private ClimateSlider landSlider;
	private final DepthSlider[] depthSliders = new DepthSlider[2];
	private Button terrainButton;
	private final BandButton[] bandButtons = new BandButton[3];
	/** Face editing has its own checklist, independent of seed-search requirements. */
	private Direction editedFace = Direction.UP;
	private final Set<Holder<Biome>> editedBiomes = new HashSet<>();
	private Set<Holder<Biome>> caveBiomes = Set.of();
	private IconToggle compass;
	private IconToggle layers;
	private enum WorldPage { SEED, TERRAIN, CLIMATE, SIZE, FACES, GENERATION, BIOMES, STRUCTURES }
	private WorldPage worldPage = WorldPage.SEED;
	private static final int CONTENT = TOP + 20;
	private static final List<SolarEditorState.Field> SIZE_FIELDS = List.of(SolarEditorState.Field.SIZE, SolarEditorState.Field.ROUNDING);
	private @Nullable Preset lastPreset;
	private @Nullable Button presetButton;
	private @Nullable Component searchOutcome;
	private Component pregenSummary = Component.empty();
	private int searchHeading;
	private boolean restoring;
	private final Map<AbstractWidget, Component> captions = new LinkedHashMap<>();
	private boolean searching;
	/** The biome that the cube highlights, which the player picked with its mark in the list. */
	private @Nullable Holder<Biome> highlighted;
	/** The structure whose places the cube shows as pins, which the player picked with its mark in the list. */
	private @Nullable ResourceKey<StructureSet> pinned;
	private @Nullable Found pinnedFound;
	private List<Vector3f> pins = List.of();
	private final AtomicInteger pinTask = new AtomicInteger();
	/** The counts of the latest search. The lists show its rates until the checked items change. */
	private volatile @Nullable SearchStats stats;
	private @Nullable Found found;
	/** The seed and settings of {@link #found}. */
	private long foundSeed;
	private @Nullable CubeSettings foundSettings;

	private CubePreviewWidget preview;
	private EditBox seedBox;
	private Button searchButton;
	private Button backButton;
	private Button forwardButton;
	private FilterList<Holder<Biome>> biomeList;
	private FilterList<Holder<Biome>> faceBiomeList;
	private FilterList<ResourceKey<StructureSet>> structureList;
	private boolean settingSeedText;
	/** True while a typed seed waits for the pause to end. */
	private boolean typedPending;
	private int typingPause;

	/** What a sampling of a seed found. */
	private record Found(CubeBiomeMap map, Set<Holder<Biome>> biomes, Set<ResourceKey<StructureSet>> structures) {
	}

	public CustomizeVanadiumScreen(CreateWorldScreen parent, WorldCreationContext context) {
		this(parent, context, parent.getUiState().getSeed().isBlank() ? ThreadLocalRandom.current().nextInt(SEARCH_SEED_BOUND) : context.options().seed());
	}

	private CustomizeVanadiumScreen(CreateWorldScreen parent, WorldCreationContext context, long seed) {
		super(parent, initialSystem(context, seed), system -> {}, Component.translatable("vanadium_worlds.customize.title"));
		this.parent = parent;
		this.settings = CubeSettings.of(context.selectedDimensions().overworld());
		NoiseBasedChunkGenerator generator = (NoiseBasedChunkGenerator) context.selectedDimensions().overworld();
		this.noises = context.worldgenLoadContext().lookupOrThrow(Registries.NOISE);
		this.structureSets = context.worldgenLoadContext().lookupOrThrow(Registries.STRUCTURE_SET);
		this.noiseSettingsHolder = generator.generatorSettings();
		this.noiseSettings = this.noiseSettingsHolder.value();
		this.registries = context.worldgenRegistries().compositeAccess();
		DimensionType dimension = context.selectedDimensions().get(LevelStem.OVERWORLD).orElseThrow().type().value();
		this.heights = LevelHeightAccessor.create(dimension.minY(), dimension.height());
		this.biomeSource = (MultiNoiseBiomeSource) generator.getBiomeSource();
		this.structureCandidates = CubeStructureMap.candidates(this.structureSets, this.biomeSource);
		String text = parent.getUiState().getSeed();
		// A seed that fits the box, so that the player can read and type it. The random seed of the options does not.
		this.seed = seed;
		this.seedText = text.isBlank() ? Long.toString(this.seed) : text;
		var home = editor.definition().body("home");
		this.settings = this.settings.withDiameterChunks((int) Math.round(home.radius() / 8)).withEdgeRounding((int) home.rounding());
		editor.initializeWorlds(worldDraft(), ((CubeSettings.Holder) (Object) generator).vanadium$planetWorlds());
		activeKey = editor.worldKey(activeWorld);
		overview.view(SolarOverviewWidget.View.TERRAIN);
		panel = Panel.WORLD;
	}

	private static SystemDefinition initialSystem(WorldCreationContext context, long seed) {
		var generator = context.selectedDimensions().overworld();
		var system = ((SystemDefinition.Holder) generator).vanadium$solarSystem();
		var settings = CubeSettings.of(generator);
		return system == null ? SystemDefinition.defaults(CubePlanetMath.getRadiusBlocks(settings.diameterChunks()), settings.edgeRounding(), seed) : system.withSeed(seed);
	}

	private static Component worldText(String key, Object... args) {
		return Component.translatable("vanadium_worlds.world_editor." + key, args);
	}

	@Override protected void init() {
		ensureTerrainWidgets();
		captions.clear();
		presetButton = null;
		worldSelector = null;
		if (terrainView() && editor.hasWorld(selected) && activeKey != editor.worldKey(selected)) restoreWorld(selected);
		overview.cubeWorlds(editor.planetSettings().keySet());
		super.init();
		refresh();
	}

	private void ensureTerrainWidgets() {
		if (preview != null) return;
		this.biomeList = new FilterList<>(
			this.minecraft, this.biomeSource.possibleBiomes(), this.requiredBiomes, BiomeColors::name, BiomeColors::color, this::requirementsChanged
		);
		this.faceBiomeList = new FilterList<>(this.minecraft, this.biomeSource.possibleBiomes(), this.editedBiomes,
			BiomeColors::name, BiomeColors::color, this::storeFaceBiomes);
		this.structureList = new FilterList<>(
			this.minecraft, this.structureCandidates.stream().flatMap(set -> set.unwrapKey().stream()).toList(), this.requiredStructures,
			CustomizeVanadiumScreen::structureName, null, this::requirementsChanged
		);
		this.structureList.setIds(key -> Component.literal(key.identifier().toString()));
		this.structureList.addFixed(BuiltinStructureSets.STRONGHOLDS);
		this.biomeList.setMarkAction(this::highlight);
		this.faceBiomeList.setMarkAction(this::highlight);
		this.structureList.setMarkAction(this::pin);
		this.preview = new CubePreviewWidget();
		this.compass = new IconToggle(COMPASS_ICON, "vanadium_worlds.customize.compass", true, this.preview::setShowDirections);
		this.preview.addOverlay(this.compass);
		this.layers = new IconToggle(PICKAXE_ICON, "vanadium_worlds.customize.layers", false, cutaway -> {
			this.preview.setCutaway(cutaway);
			this.refreshClimateButton();
		});
		this.preview.addOverlay(this.layers);
		this.preview.setLayerListener((deepslate, core) -> {
			this.settings = this.settings.withLayerDepths(deepslate, core);
			this.refresh();
		});
		this.caveBiomes = CubeClimate.caveBiomes(((CubeClimate.Source) this.biomeSource).vanadium$parameters());
		this.faceBiomeList.edit(this.editedBiomes, biome -> !this.caveBiomes.contains(biome), this::storeFaceBiomes);
		this.climateButton = Button.builder(Component.empty(), button -> {
			CubeSettings.ClimateMode[] modes = CubeSettings.ClimateMode.values();
			this.settings = this.settings.withClimate(modes[(this.settings.climate().ordinal() + 1) % modes.length]);
			this.refresh();
		}).build();
		this.temperatureSlider = new ClimateSlider("vanadium_worlds.customize.temperature.short", shift -> {
			this.settings = this.settings.withTemperature(shift);
			this.refresh();
		});
		this.humiditySlider = new ClimateSlider("vanadium_worlds.customize.humidity.short", shift -> {
			this.settings = this.settings.withHumidity(shift);
			this.refresh();
		});
		this.landSlider = new ClimateSlider("vanadium_worlds.customize.land.short", land -> {
			this.settings = this.settings.withLand(land);
			this.refresh();
		});
		this.terrainButton = Button.builder(Component.empty(), button -> {
			this.settings = this.settings.withFlat(this.settings.flat().isPresent() ? Optional.empty() : Optional.of(FlatLayers.DEFAULT));
			this.refresh();
			rebuild();
		}).build();
		for (int i = 0; i < this.bandButtons.length; i++) {
			int band = i;
			Component name = Component.translatable("vanadium_worlds.customize.flat.band." + band);
			this.bandButtons[i] = new BandButton(name, () -> {
				FlatLayers flat = this.settings.flat().orElse(FlatLayers.DEFAULT);
				openChild(new BlockPickerScreen(this, Component.translatable("vanadium_worlds.customize.flat.pick", name), flat.band(band), block -> {
					this.settings = this.settings.withFlat(Optional.of(flat.withBand(band, block)));
					recordWorld();
				}));
			});
		}
		this.preview.setFaceListener(this::editFace);
		this.preview.setFaceMarks(this::faceColors);
		this.seedBox = new EditBox(this.font, 100, 20, Component.translatable("selectWorld.enterSeed")) {
			@Override
			public void setFocused(boolean focused) {
				super.setFocused(focused);
				if (!focused) loadTypedSeed();
			}
		};
		this.seedBox.setMaxLength(64);
		this.seedBox.setValue(this.seedText);
		this.seedBox.setResponder(this::onSeedTyped);
		this.backButton = Button.builder(Component.literal("‹"), button -> this.step(-1))
			.tooltip(Tooltip.create(Component.translatable("vanadium_worlds.customize.history.back")))
			.build();
		this.forwardButton = Button.builder(Component.literal("›"), button -> this.step(1))
			.tooltip(Tooltip.create(Component.translatable("vanadium_worlds.customize.history.forward")))
			.build();
		if (this.history.isEmpty()) {
			this.history.add(this.seedText);
		}
		this.searchButton = Button.builder(Component.empty(), button -> this.toggleSearch()).build();
		configureFace(editedFace);
	}

	@Override public void added() {
		super.added();
		if (this.preview != null) this.refresh();
	}

	/** Samples the seed again if the map is out of date. */
	private void refresh() {
		recordWorld();
		if (inputSettings != null && !sameMap(settings, inputSettings)) {
			task.incrementAndGet(); searching = false; samplingFailure = null; clearRates();
		}
		inputSettings = settings;
		this.refreshClimateButton();
		this.showFound();
		if (!this.searching && samplingFailure == null && (this.found == null || this.foundSeed != this.seed || !sameMap(this.settings, this.foundSettings))) {
			this.sample();
		}
		this.refreshSearchButton();
		this.refreshHistoryButtons();
		this.refreshPresetButton();
	}

	@Override protected boolean hasWorld() { return true; }

	@Override protected Component headerSummary(int available) {
		if (panel != Panel.WORLD) return worldText("system_summary", editor.definition().bodies().size());
		var summary = worldText("summary", effectiveSeedText(), settings.diameterChunks());
		return font.width(summary) <= available ? summary : worldText("diameter", settings.diameterChunks());
	}

	@Override protected boolean buildTerrainPreview(int x, int y, int width, int height) {
		if (!terrainView() || !editor.hasWorld(selected)) return false;
		int size = Math.max(20, Math.min(width, height));
		preview.setRectangle(size, size, x + (width - size) / 2, y + (height - size) / 2);
		addRenderableWidget(preview);
		int toolbarY = panel == Panel.WORLD ? NAV : y + 2;
		boolean named = panel == Panel.WORLD && width >= 340;
		compass.showLabel(named);
		layers.showLabel(named);
		compass.setPosition(x + 2, toolbarY);
		layers.setPosition(x + width - layers.getWidth() - 2, toolbarY);
		addRenderableWidget(compass);
		addRenderableWidget(layers);
		return true;
	}

	@Override protected boolean buildTerrainControls(int x, int y, int width) {
		if (!editor.hasWorld(selected)) return false;
		button(x, y, width, worldText("face_biomes"), () -> editFace(editedFace), "face_biomes.help");
		return true;
	}

	private <T extends AbstractWidget> T setting(T widget, int index, Component label) {
		if (index < fieldOffset || index >= fieldOffset + fieldRows) return widget;
		widget.setRectangle(panelWidth - 8, 18, panelX + 4, fieldTop + (index - fieldOffset) * ROW + 11);
		widget.visible = true;
		addRenderableWidget(widget);
		captions.put(widget, label);
		return widget;
	}

	private Button settingButton(int index, Component label, Runnable action, String help) {
		var widget = Button.builder(label, b -> action.run()).tooltip(Tooltip.create(worldText(help))).build();
		return setting(widget, index, Component.empty());
	}

	private void buildSettings() {
		if (worldPage == WorldPage.FACES) {
			button(panelX + 4, CONTENT, panelWidth / 2 - 6, Component.translatable("vanadium_worlds.customize.face." + editedFace.getSerializedName()), () -> {
				configureFace(SeamLayout.FACES[(SeamLayout.indexOf(editedFace) + 1) % 6]); rebuild();
			}, "face_biomes.help");
			button(panelX + panelWidth / 2 + 2, CONTENT, panelWidth / 2 - 6, worldText("all_biomes"), () -> {
				editedBiomes.clear(); storeFaceBiomes(); rebuild();
			}, "face_biomes.help");
			buildList(faceBiomeList, CONTENT + 22, mainBottom);
			return;
		}
		if (worldPage == WorldPage.SIZE) {
			beginRows(CONTENT, SIZE_FIELDS.size(), worldText("size_and_rounding"));
			buildFields(SIZE_FIELDS);
		} else if (worldPage == WorldPage.TERRAIN) {
			beginRows(CONTENT, settings.flat().isPresent() ? 6 : 3, worldText("layers"));
			setting(terrainButton, 0, worldText("terrain_mode"));
			int[] depths = settings.layerDepths();
			int max = Math.min(CubePlanetMath.MAX_CRUST_DEPTH, CubePlanetMath.getRadiusBlocks(settings.diameterChunks()) - 1);
			setting(depthSlider(false, 1, max - 1, depths[0]), 1, worldText("deepslate_depth"));
			setting(depthSlider(true, 2, max, depths[1]), 2, worldText("core_depth"));
			if (settings.flat().isPresent()) for (int i = 0; i < bandButtons.length; i++)
				setting(bandButtons[i], 3 + i, Component.translatable("vanadium_worlds.customize.flat.band." + i));
		} else if (worldPage == WorldPage.CLIMATE) {
			beginRows(CONTENT, 5, worldText("climate"));
			setting(climateButton, 0, worldText("climate_pattern"));
			setting(temperatureSlider, 1, worldText("temperature"));
			setting(humiditySlider, 2, worldText("humidity"));
			setting(landSlider, 3, worldText("land"));
			presetButton = settingButton(4, worldText("presets"), this::openPresets, "presets_scope");
		} else {
			beginRows(CONTENT, 2, worldText("generation"));
			var pregen = settingButton(0, Component.translatable("vanadium_worlds.customize.pregen." + settings.pregen().getSerializedName()), () -> {
				var values = CubeSettings.Pregen.values();
				settings = settings.withPregen(values[(settings.pregen().ordinal() + 1) % values.length]); refresh(); rebuild();
			}, "pregen.help");
			captions.put(pregen, Component.translatable("vanadium_worlds.customize.pregen"));
			pregen.active = CubePregen.supports(settings);
			pregenSummary = !pregen.active ? worldText("pregen.unavailable", CubePregen.MAX_DIAMETER_CHUNKS)
				: Component.translatable(settings.pregen() == CubeSettings.Pregen.OFF ? "vanadium_worlds.customize.pregen.none"
					: "vanadium_worlds.customize.pregen.columns", CubePregen.count(settings));
			pregen.setTooltip(Tooltip.create(pregenSummary));
			if (!pregen.active) pregen.setMessage(worldText("pregen.disabled"));
			var sources = settingButton(1, CommonComponents.optionStatus(settings.extraItemSources()), () -> {
				settings = settings.withExtraItemSources(!settings.extraItemSources()); refresh(); rebuild();
			}, "sources.help");
			captions.put(sources, Component.translatable("vanadium_worlds.customize.extra_item_sources"));
		}
	}

	private AbstractSliderButton depthSlider(boolean core, int min, int max, int initial) {
		var slider = new DepthSlider(core, min, max, initial);
		depthSliders[core ? 1 : 0] = slider;
		return slider;
	}
	private final class DepthSlider extends AbstractSliderButton {
		private final boolean core;
		private final int min, max;
		DepthSlider(boolean core, int min, int max, int initial) {
			super(0, 0, 100, 18, Component.empty(), 0);
			this.core = core; this.min = min; this.max = max; show(initial);
		}
		void show(int depth) {
			value = Math.clamp((depth - min) / (double) (max - min), 0, 1);
			setMessage(worldText("blocks", depth));
		}
		@Override protected void updateMessage() {}
		@Override protected void applyValue() {
			int depth = min + (int) Math.round(value * (max - min));
			int[] depths = settings.layerDepths();
			if (core) depths[1] = Math.max(depths[0] + 1, depth);
			else depths[0] = Math.min(depths[1] - 1, depth);
			settings = settings.withLayerDepths(depths[0], depths[1]);
			refresh();
		}
	}

	private boolean requirementsPage() {
		return worldPage == WorldPage.BIOMES || worldPage == WorldPage.STRUCTURES;
	}

	private void section(WorldPage target) {
		beforeAction();
		fieldOffset = 0;
		worldPage = target;
		rebuild();
	}

	private void worldTabs(int y, WorldPage first, WorldPage second, WorldPage third) {
		int w = (panelWidth - 10) / 3;
		int x = panelX;
		for (WorldPage target : List.of(first, second, third)) {
			int span = target == third ? panelX + panelWidth - x : w - 2;
			var key = target.name().toLowerCase(Locale.ROOT);
			var label = target == WorldPage.SEED && requirementsPage() ? worldText("back_seed") : worldText("tab." + key);
			addRenderableWidget(new EditorTab(x, y, span, label, target == worldPage, () -> section(target), worldText("tab." + key + ".help")));
			x += w;
		}
	}

	@Override protected void buildWorld() {
		int previewWidth = panelX - GAP * 2;
		int hintHeight = previewWidth >= 258 && height >= 300 ? 16 : 0;
		buildTerrainPreview(GAP, TOP, previewWidth, mainBottom - TOP - hintHeight);
		var planets = editor.definition().bodies().stream().map(b -> b.id()).filter(editor::hasWorld).toList();
		if (planets.size() > 1) {
			int x = compass.getRight() + 4, width = layers.getX() - x - 4;
			int index = planets.indexOf(activeWorld);
			String name = editor.bodyLabel(activeWorld);
			String suffix = " ›";
			if (font.width(name + suffix) > width - 8) suffix = " " + (index + 1) + "/" + planets.size() + suffix;
			String label = clipped(name, width - 8 - font.width(suffix)) + suffix;
			worldSelector = button(x, NAV + 1, width, Component.literal(label),
				() -> select(planets.get((index + 1) % planets.size())), "world.help");
			worldSelector.setTooltip(Tooltip.create(worldText("switch", name, index + 1, planets.size(), settings.diameterChunks())));
		}
		if (requirementsPage()) {
			worldTabs(NAV, WorldPage.SEED, WorldPage.BIOMES, WorldPage.STRUCTURES);
			buildList(worldPage == WorldPage.BIOMES ? biomeList : structureList, TOP, mainBottom - 38);
			buildSearch(mainBottom - 34, false);
		} else {
			worldTabs(NAV, WorldPage.SEED, WorldPage.TERRAIN, WorldPage.CLIMATE);
			worldTabs(NAV + 20, WorldPage.SIZE, WorldPage.FACES, WorldPage.GENERATION);
			if (worldPage == WorldPage.SEED) buildSeed();
			else buildSettings();
		}
	}

	private void buildList(FilterList<?> list, int y, int bottom) {
		var filter = list.filterBox();
		filter.setRectangle(panelWidth - 32, 18, panelX + 4, y);
		addRenderableWidget(filter);
		button(panelX + panelWidth - 24, y, 20, Component.literal("×"), () -> filter.setValue(""), "clear_filter.help");
		list.updateSizeAndPosition(panelWidth, bottom - y - 22, panelX, y + 22);
		addRenderableWidget(list);
	}

	private void buildSeed() {
		int x = panelX + 4, w = panelWidth - 8;
		int gap = Math.clamp((mainBottom - CONTENT - 111) / 7, 2, 7);
		int y = CONTENT + 12;
		backButton.setRectangle(18, 18, x, y);
		seedBox.setRectangle(w - 42, 18, x + 21, y);
		forwardButton.setRectangle(18, 18, x + w - 18, y);
		addRenderableWidget(backButton);
		addRenderableWidget(seedBox);
		addRenderableWidget(forwardButton);
		y += 18 + gap;
		button(x, y, w / 2 - 2, worldText("random"), this::randomSeed, "random.help");
		button(x + w / 2 + 2, y, w / 2 - 2, worldText("copy"), this::copySeed, "copy.help");
		y += 18 + gap;
		presetButton = button(x, y, w, worldText("presets"), this::openPresets, "presets.help");
		buildSearch(y + 18 + 2 * gap, true);
	}

	private void buildSearch(int y, boolean showFilters) {
		searchHeading = y;
		int x = panelX + 4, w = panelWidth - 8;
		y += 12;
		if (showFilters) {
			Component structures = structuresOff() ? Component.translatable("vanadium_worlds.customize.structures.off")
				: worldText("structure_count", requiredStructures.size());
			int right = Math.clamp(font.width(structures) + 10, (w - 4) / 2, w - 78);
			button(x, y, w - 4 - right, worldText("biome_count", requiredBiomes.size()), () -> section(WorldPage.BIOMES), "requirements.help");
			button(x + w - right, y, right, structures, () -> section(WorldPage.STRUCTURES),
				structuresOff() ? "structures_off.help" : "requirements.help");
			y += height >= 280 ? 22 : 20;
		}
		searchButton.setRectangle(w, 18, x, y);
		addRenderableWidget(searchButton);
	}

	private void openPresets() {
		openChild(new PresetScreen(this, PRESETS, displayedPreset(), this::usePreset));
	}

	private Preset displayedPreset() {
		Preset current = currentPreset();
		if (lastPreset != null && !lastPreset.name().getString().isBlank() && lastPreset.matches(current)) return lastPreset;
		return PRESETS.stream().filter(p -> p.matches(current)).findFirst().orElse(current);
	}

	private void refreshPresetButton() {
		if (presetButton == null) return;
		Preset match = displayedPreset();
		Component name = match.name();
		if (name.getString().isBlank()) name = worldText("custom");
		else if (PRESETS.getFirst().matches(match) && name.getString().equals(PRESETS.getFirst().name().getString())) name = worldText("default");
		Component label = worldText("preset_name", name);
		presetButton.setMessage(font.width(label) > panelWidth - 16 ? worldText("presets") : label);
		presetButton.setTooltip(Tooltip.create(label.copy().append("\n").append(worldText("presets_scope"))));
	}

	@Override protected void drawWorld(GuiGraphicsExtractor g) {
		int center = panelX / 2;
		int space = panelX - 20 - Math.max(compass.getWidth(), layers.getWidth()) * 2;
		String blocks = worldText("blocks", settings.diameterChunks() * 16).getString();
		String body = clipped(space < 115 ? blocks : editor.bodyLabel(activeWorld) + " · " + blocks, space);
		if (worldSelector == null) g.text(font, body, center - font.width(body) / 2, NAV + 6, 0xffbee3ee, false);
		if (panelX - GAP * 2 >= 258 && height >= 300) {
			Component hint = worldText(layers.on() ? "layers_hint" : compass.on() ? "preview_hint" : "labels_hint");
			g.text(font, clipped(hint.getString(), panelX - GAP * 2), GAP + 2, mainBottom - 12, 0xff93b3cb, false);
		}
		for (var entry : captions.entrySet()) {
			if (!children().contains(entry.getKey())) continue;
			g.text(font, clipped(entry.getValue().getString(), panelWidth - 8), panelX + 4, entry.getKey().getY() - 11, 0xffaac4d8, false);
		}
		if (worldPage == WorldPage.SEED)
			g.text(font, worldText(activeWorld.equals("home") ? "seed" : "planet_seed"), panelX + 4, CONTENT + 1, 0xff8ddad9, false);
		if (worldPage == WorldPage.SEED || requirementsPage()) {
			g.text(font, clipped(searchStatus().getString(), panelWidth - 8), panelX + 4, searchHeading,
				samplingFailure != null ? 0xffff958a : searching ? 0xffffd88b : 0xff8ddad9, false);
		}
		if (worldPage == WorldPage.SEED) description(g, searchButton.getBottom() + 8, worldText("presets_scope"));
		if (worldPage == WorldPage.SIZE) description(g, fieldTop + 2 * ROW, worldText("size.help"));
		if (worldPage == WorldPage.GENERATION) description(g, fieldTop + 2 * ROW, pregenSummary);
	}

	private void description(GuiGraphicsExtractor g, int y, Component message) {
		var lines = font.split(message, panelWidth - 8);
		if (y + lines.size() * 11 > mainBottom) return;
		for (var line : lines) {
			g.text(font, line, panelX + 4, y, 0xff9db9cd, false);
			y += 11;
		}
	}

	private WorldDraft worldDraft() {
		var preset = currentPreset();
		return new WorldDraft(settings, seed, seedText, preset.biomes(), preset.structures());
	}
	private void recordWorld() {
		if (restoring) return;
		if (typedPending) { loadTypedSeed(); return; }
		var previous = editor.definition();
		editor.world(activeWorld, worldDraft());
		if (previous != editor.definition()) resetPrediction();
	}
	@Override protected void beforeAction() {
		clearNotice(); recordWorld();
	}
	@Override protected boolean pendingSeed() { return typedPending; }
	@Override protected void configurationChanged() {
		restoreWorld(editor.hasWorld(activeWorld) ? activeWorld : "home");
	}

	private void restoreWorld(String id) {
		var world = editor.world(id);
		var key = editor.worldKey(id);
		boolean switching = activeKey != key;
		// A solar-only change should not discard a search in the other tab.
		if (!switching && world.equals(worldDraft())) return;
		restoring = true;
		// Invalidate both work queues before changing their target, even for identical seeds.
		task.incrementAndGet(); pinTask.incrementAndGet();
		if (switching) {
			var sampled = found != null && foundSeed == seed && sameMap(settings, foundSettings) ? found : null;
			views.put(activeKey, new WorldView(worldDraft(), history, historyAt, editedFace, lastPreset, highlighted, pinned,
				sampled, searching ? null : stats, searchOutcome, biomeList.filterBox().getValue(),
				structureList.filterBox().getValue(), faceBiomeList.filterBox().getValue()));
		}
		searching = typedPending = false;
		samplingFailure = null; pinnedFound = null; pins = List.of(); clearRates();
		settings = world.settings(); seed = world.seed(); seedText = world.seedText(); inputSettings = settings;
		if (switching) {
			activeWorld = id;
			activeKey = key;
			var saved = views.remove(key);
			history = saved == null ? new ArrayList<>() : saved.history();
			historyAt = saved == null ? 0 : saved.at();
			editedFace = saved == null ? Direction.UP : saved.face();
			lastPreset = saved == null ? null : saved.preset();
			highlighted = saved == null ? null : saved.highlight();
			pinned = saved == null ? null : saved.pin();
			biomeList.filterBox().setValue(saved == null ? "" : saved.biomes());
			structureList.filterBox().setValue(saved == null ? "" : saved.structures());
			faceBiomeList.filterBox().setValue(saved == null ? "" : saved.faces());
			found = null;
			if (saved != null && saved.draft().equals(world)) {
				found = saved.found(); foundSeed = seed; foundSettings = settings;
				stats = saved.stats(); searchOutcome = saved.outcome();
				if (stats != null) {
					biomeList.setRates(stats::biomeRate);
					structureList.setRates(structuresOff() ? null : stats::structureRate);
				}
			}
		}
		settingSeedText = true; seedBox.setValue(seedText); settingSeedText = false;
		// Keep the seed arrows aligned with the seed restored by shared Undo/Redo.
		String restored = effectiveSeedText();
		if (history.isEmpty() || !history.get(historyAt).equals(restored)) {
			int index = history.lastIndexOf(restored);
			if (index >= 0) historyAt = index;
			else remember(restored);
		}
		requiredBiomes.clear();
		biomeSource.possibleBiomes().stream().filter(b -> b.unwrapKey().map(k -> world.biomes().contains(k.identifier())).orElse(false)).forEach(requiredBiomes::add);
		requiredStructures.clear();
		structureCandidates.stream().flatMap(s -> s.unwrapKey().stream()).filter(k -> world.structures().contains(k.identifier())).forEach(requiredStructures::add);
		configureFace(editedFace);
		refresh(); restoring = false;
	}
	private void requirementsChanged() {
		task.incrementAndGet(); searching = false;
		clearRates(); recordWorld(); refresh();
	}
	@Override protected void complete(SystemDefinition definition) { applySettings(); }

	@Override protected Component terrainStatus() {
		if (!editor.hasWorld(selected)) return super.terrainStatus();
		if (samplingFailure != null) return worldText("preview.failed");
		if (searching) return worldText("preview.searching", searchStatus());
		if (typedPending || found == null || foundSeed != seed || !sameMap(settings, foundSettings))
			return worldText(found == null ? "preview.loading" : "preview.updating");
		return width < 553 ? worldText("summary", effectiveSeedText(), settings.diameterChunks())
			: worldText("preview.ready", editor.bodyLabel(activeWorld));
	}

	@Override public Component getNarrationMessage() {
		return title.copy().append(". ").append(worldText("screen.help"));
	}

	@Override
	public void tick() {
		super.tick();
		if (this.typedPending && --this.typingPause <= 0) {
			this.loadTypedSeed();
		}
	}

	private void onSeedTyped(String text) {
		if (this.settingSeedText) {
			return;
		}
		clearNotice();
		this.seedText = text;
		this.samplingFailure = null;
		this.searchOutcome = null;
		this.task.incrementAndGet();
		this.searching = false;
		this.typedPending = true;
		this.typingPause = TYPING_PAUSE_TICKS;
		this.refreshSearchButton();
		this.refreshHistoryButtons();
		updateButtons();
	}

	/** Loads the seed that the player typed, now instead of after the pause. */
	private void loadTypedSeed() {
		if (!this.typedPending) {
			return;
		}
		this.typedPending = false;
		this.seed = WorldOptions.parseSeed(this.seedText).orElseGet(WorldOptions::randomSeed);
		this.remember(effectiveSeedText());
		this.refreshHistoryButtons();
		recordWorld();
		this.sample();
	}

	private void randomSeed() {
		clearNotice();
		loadTypedSeed();
		task.incrementAndGet();
		searching = false;
		searchOutcome = null;
		long next;
		do { next = ThreadLocalRandom.current().nextInt(SEARCH_SEED_BOUND); } while (next == seed);
		showSeed(next);
		sample();
		refreshSearchButton();
	}

	private void copySeed() {
		loadTypedSeed();
		minecraft.keyboardHandler.setClipboard(effectiveSeedText());
		inform(worldText("copied"));
	}

	/** A blank field has already resolved to a random seed. Copy, history and Done must agree. */
	private String effectiveSeedText() {
		return seedText.isBlank() ? Long.toString(seed) : seedText;
	}

	/** The filters and the climate on the screen, as a preset without a name. */
	private Preset currentPreset() {
		Set<Identifier> biomes = new HashSet<>();
		this.requiredBiomes.forEach(biome -> biome.unwrapKey().ifPresent(key -> biomes.add(key.identifier())));
		Set<Identifier> structures = new HashSet<>();
		this.requiredStructures.forEach(key -> structures.add(key.identifier()));
		return new Preset(
			Component.empty(), Preset.SAVED_ICON, biomes, structures, this.settings.temperature(), this.settings.humidity(), this.settings.land(), this.settings.climate(), this.settings.faceBiomes()
		);
	}

	private void usePreset(Preset preset) {
		// A preset replaces the whole climate: what it does not set goes back to the default.
		this.lastPreset = preset;
		this.settings = this.settings.withTemperature(preset.temperature).withHumidity(preset.humidity).withLand(preset.land)
			.withClimate(preset.climate).withFaceBiomes(preset.faceBiomes);
		this.configureFace(this.editedFace);
		this.requiredBiomes.clear();
		for (Holder<Biome> biome : this.biomeSource.possibleBiomes()) {
			if (biome.unwrapKey().map(key -> preset.biomes.contains(key.identifier())).orElse(false)) {
				this.requiredBiomes.add(biome);
			}
		}
		this.requiredStructures.clear();
		for (Holder<StructureSet> set : this.structureCandidates) {
			set.unwrapKey().filter(key -> preset.structures.contains(key.identifier())).ifPresent(this.requiredStructures::add);
		}
		this.task.incrementAndGet(); this.searching = false;
		clearRates(); refresh();
		inform(worldText(structuresOff() && !requiredStructures.isEmpty() ? "preset_structures_off" : "preset_applied"));
	}

	/** Makes the seed the newest entry of the history, and drops the entries after the one that shows. */
	private void remember(String text) {
		if (text.isBlank() || this.historyAt < this.history.size() && this.history.get(this.historyAt).equals(text)) {
			return;
		}
		while (this.history.size() > this.historyAt + 1) {
			this.history.removeLast();
		}
		this.history.add(text);
		if (this.history.size() > HISTORY_SIZE) {
			this.history.removeFirst();
		}
		this.historyAt = this.history.size() - 1;
		this.refreshHistoryButtons();
	}

	private void step(int direction) {
		clearNotice();
		loadTypedSeed();
		this.historyAt = Mth.clamp(this.historyAt + direction, 0, this.history.size() - 1);
		this.task.incrementAndGet();
		this.searching = false;
		this.searchOutcome = null;
		this.seedText = this.history.get(this.historyAt);
		this.seed = WorldOptions.parseSeed(this.seedText).orElseGet(WorldOptions::randomSeed);
		this.settingSeedText = true;
		this.seedBox.setValue(this.seedText);
		this.seedBox.moveCursorToStart(false);
		this.settingSeedText = false;
		recordWorld();
		this.sample();
		this.refreshSearchButton();
		this.refreshHistoryButtons();
	}

	private void refreshHistoryButtons() {
		this.backButton.active = typedPending || this.historyAt > 0;
		this.forwardButton.active = !typedPending && this.historyAt < this.history.size() - 1;
	}

	private void toggleSearch() {
		clearNotice();
		if (samplingFailure != null) {
			samplingFailure = null; sample(); refreshSearchButton();
		} else if (this.searching) {
			this.task.incrementAndGet();
			this.searching = false;
			this.settleOnBest();
			this.refreshSearchButton();
		} else {
			this.startSearch();
		}
	}

	/**
	 * Tries random seeds on several threads until one has everything that is required. With nothing required, the first
	 * seed it tries is the one. The search also keeps the seed that has the most of the required items: Stop leaves the
	 * screen on that seed.
	 */
	private void startSearch() {
		this.loadTypedSeed();
		this.searchOutcome = null;
		int id = this.task.incrementAndGet();
		BooleanSupplier stop = () -> this.task.get() != id;
		Set<Holder<Biome>> wantedBiomes = Set.copyOf(this.requiredBiomes);
		Set<ResourceKey<StructureSet>> wantedStructures = this.structuresOff() ? Set.of() : Set.copyOf(this.requiredStructures);
		CubeSettings settings = this.settings;
		SearchStats stats = SearchStats.of(wantedBiomes, wantedStructures);
		this.stats = stats;
		this.biomeList.setRates(stats::biomeRate);
		this.structureList.setRates(this.structuresOff() ? null : stats::structureRate);
		this.searching = true;
		this.showFound();
		this.refreshSearchButton();
		BooleanSupplier halt = () -> stop.getAsBoolean() || stats.finished().get();
		for (int i = 0; i < SEARCH_THREADS; i++) {
			run(() -> {
				try { this.searchSeeds(stats, wantedBiomes, wantedStructures, settings, stop, halt); }
				catch (RuntimeException error) { failed(error, stop); }
			});
		}
	}

	/** One thread of a search. {@code stop} ends the search, {@code halt} also ends it when another thread found the seed. */
	private void searchSeeds(
		SearchStats stats, Set<Holder<Biome>> wantedBiomes, Set<ResourceKey<StructureSet>> wantedStructures, CubeSettings settings,
		BooleanSupplier stop, BooleanSupplier halt
	) {
		Random random = ThreadLocalRandom.current();
		while (!halt.getAsBoolean()) {
			long seed = random.nextInt(SEARCH_SEED_BOUND);
			CubeBiomeMap.Sampler sampler = this.sampler(settings, seed);
			CubeBiomeMap quick = sampler.sample(SEARCH_CELLS, wantedBiomes.isEmpty() ? null : wantedBiomes, halt);
			if (quick == null) {
				return;
			}
			stats.tried().incrementAndGet();
			int score = 0;
			for (Holder<Biome> biome : wantedBiomes) {
				if (quick.present.contains(biome)) {
					score++;
					stats.biomeHits().get(biome).incrementAndGet();
				}
			}
			// The structures cost much more than the biomes. A seed that cannot beat the best so far is not worth them.
			// The generator decides if a structure generates, so the hits and the score count only what it makes.
			StructureVerifier verifier = null;
			if (!wantedStructures.isEmpty() && score + wantedStructures.size() > stats.best().get().score()) {
				verifier = this.verifier(settings, seed);
				Set<ResourceKey<StructureSet>> structures = this.structures(sampler, settings, wantedStructures, verifier, quick, halt);
				stats.structuresChecked().incrementAndGet();
				structures.forEach(key -> stats.structureHits().get(key).incrementAndGet());
				score += structures.size();
			}
			if (score < stats.total()) {
				stats.offer(score, seed);
				continue;
			}
			if (!stats.finished().compareAndSet(false, true)) {
				return;
			}
			CubeBiomeMap full = sampler.sample(PREVIEW_CELLS, null, stop);
			if (full == null) {
				return;
			}
			// Both maps are samples of the same world, so a biome in either one is in the world.
			Set<Holder<Biome>> biomes = new HashSet<>(full.present);
			biomes.addAll(quick.present);
			Found result = new Found(full, biomes, this.structures(sampler, settings, null, verifier != null ? verifier : this.verifier(settings, seed), full, stop));
			this.minecraft.execute(() -> {
				if (!stop.getAsBoolean()) {
					this.searching = false;
					this.showSeed(seed);
					this.setFound(result, seed, settings);
					this.searchOutcome = stats.total() == 0 ? worldText("search.random") : worldText("search.matched", stats.tried().get());
					this.refreshSearchButton();
				}
			});
			return;
		}
	}

	/** Puts a seed in the seed box and the history. The caller samples it. */
	private void showSeed(long seed) {
		this.seed = seed;
		this.seedText = Long.toString(seed);
		this.settingSeedText = true;
		this.seedBox.setValue(this.seedText);
		this.seedBox.moveCursorToStart(false);
		this.settingSeedText = false;
		this.remember(this.seedText);
		recordWorld();
	}

	/** After Stop: the screen shows the seed with the most required items that the search saw, if it had any. */
	private void settleOnBest() {
		SearchStats stats = this.stats;
		SearchStats.Best best = stats == null ? null : stats.best().get();
		if (best != null && best.score() > 0) {
			this.showSeed(best.seed());
			this.searchOutcome = worldText("search.stopped_best", best.score(), stats.total());
			this.sample();
		} else {
			this.searchOutcome = worldText("search.stopped");
			// The search may have cut off the sampling of the shown seed.
			this.refresh();
		}
	}

	private void clearRates() {
		this.stats = null;
		this.searchOutcome = null;
		this.biomeList.setRates(null);
		this.structureList.setRates(null);
	}

	/** Samples the shown seed for the preview. The screen keeps showing the last map, its counts and its marks until the new ones come. */
	private void sample() {
		if (task.get() == samplingTask && samplingSeed == seed && sameMap(settings, samplingSettings)) return;
		int id = this.task.incrementAndGet();
		samplingFailure = null;
		samplingTask = id; samplingSeed = seed; samplingSettings = settings;
		BooleanSupplier stop = () -> this.task.get() != id;
		long seed = this.seed;
		CubeSettings settings = this.settings;
		this.showFound();
		run(() -> {
			try {
				CubeBiomeMap.Sampler sampler = this.sampler(settings, seed);
				CubeBiomeMap map = sampler.sample(PREVIEW_CELLS, null, stop);
				if (map != null && !stop.getAsBoolean()) {
					Found result;
					synchronized (structureLock) {
						if (stop.getAsBoolean()) return;
						result = new Found(map, map.present, this.structures(sampler, settings, null, this.verifier(settings, seed), map, stop));
					}
					this.minecraft.execute(() -> {
						if (!stop.getAsBoolean()) {
							samplingTask = -1;
							this.setFound(result, seed, settings);
						}
					});
				}
			} catch (RuntimeException error) { failed(error, stop); }
		});
	}

	private void failed(RuntimeException error, BooleanSupplier stop) {
		LOGGER.error("Cannot complete terrain preview", error);
		minecraft.execute(() -> {
			if (stop.getAsBoolean()) return;
			task.incrementAndGet(); searching = false; samplingTask = -1; samplingFailure = error.toString();
			inform(worldText("preview.failed"));
			showFound(); refreshSearchButton();
		});
	}

	private Set<ResourceKey<StructureSet>> structures(
		CubeBiomeMap.Sampler sampler, CubeSettings settings, @Nullable Set<ResourceKey<StructureSet>> wanted, @Nullable StructureVerifier verifier,
		CubeBiomeMap map, BooleanSupplier stop
	) {
		synchronized (structureLock) {
			if (stop.getAsBoolean()) return Set.of();
			return CubeStructureMap.find(sampler, settings, this.structureSets, this.biomeSource, this.structureCandidates, wanted, verifier, map, stop);
		}
	}

	/** A failed generator check must not be presented as a successful search. */
	private StructureVerifier verifier(CubeSettings settings, long seed) {
		try {
			synchronized (this) {
				if (this.templates == null) {
					this.templates = StructureVerifier.templates(this.registries);
				}
			}
			return new StructureVerifier(
				this.registries, this.noiseSettingsHolder, this.noises, this.biomeSource, this.structureSets, settings, seed, this.templates, this.heights
			);
		} catch (IOException e) {
			throw new java.io.UncheckedIOException("Cannot load structure templates", e);
		}
	}

	private CubeBiomeMap.Sampler sampler(CubeSettings settings, long seed) {
		return new CubeBiomeMap.Sampler(this.noises, this.noiseSettings, this.biomeSource, settings, seed);
	}

	private static void run(Runnable work) {
		Thread thread = new Thread(work, "Vanadium preview");
		thread.setDaemon(true);
		thread.start();
	}

	private void setFound(Found found, long seed, CubeSettings settings) {
		this.found = found;
		this.foundSeed = seed;
		this.foundSettings = settings;
		this.showFound();
	}

	/** A click on the mark of a biome highlights it on the cube, and a second click ends that. */
	private void highlight(Holder<Biome> biome) {
		this.highlighted = this.highlighted == biome ? null : biome;
		this.preview.pause();
		this.showFound();
	}

	/** A click on the mark of a structure pins its places on the cube, and a second click ends that. */
	private void pin(ResourceKey<StructureSet> key) {
		pinTask.incrementAndGet();
		if (this.pinned == key || this.found == null) {
			this.pinned = null;
			this.pins = List.of();
		} else {
			this.pinned = key;
			this.loadPins();
		}
		this.preview.pause();
		this.showFound();
	}

	/** Finds the places of the pinned structure on the shown seed. The cube shows no pins until they come. */
	private void loadPins() {
		int id = pinTask.incrementAndGet();
		BooleanSupplier stop = () -> pinTask.get() != id;
		ResourceKey<StructureSet> key = this.pinned;
		Found found = this.found;
		this.pinnedFound = found;
		this.pins = List.of();
		CubeSettings settings = this.foundSettings;
		long seed = this.foundSeed;
		run(() -> {
			try {
				List<Vector3f> points;
				if (key == BuiltinStructureSets.STRONGHOLDS) {
					points = CubeStructureMap.strongholdPositions(settings, seed);
				} else {
					Holder<StructureSet> set = this.structureCandidates.stream().filter(candidate -> candidate.is(key)).findFirst().orElseThrow();
					synchronized (structureLock) {
						if (stop.getAsBoolean()) return;
						points = CubeStructureMap.positions(this.sampler(settings, seed), settings, this.structureSets, this.biomeSource, set, this.verifier(settings, seed), stop);
					}
				}
				this.minecraft.execute(() -> {
					if (!stop.getAsBoolean()) {
						this.pins = points;
						this.showFound();
					}
				});
			} catch (RuntimeException error) { failed(error, stop); }
		});
	}

	/** Cached results include generator-verified structures, so layers and flat blocks are dependencies too. */
	private static boolean sameMap(CubeSettings a, @Nullable CubeSettings b) {
		return b != null && mapKey(a).equals(mapKey(b));
	}

	/** Pre-generation and item sources do not affect sampled terrain or structure starts. */
	private static CubeSettings mapKey(CubeSettings settings) {
		return settings.withPregen(CubeSettings.Pregen.OFF).withExtraItemSources(false);
	}

	/** Whether Generate Structures is off in the world options. The structure list then has no effect. */
	private boolean structuresOff() {
		return !this.parent.getUiState().isGenerateStructures();
	}

	private void showFound() {
		Found found = this.found;
		if (this.structuresOff()) {
			pinTask.incrementAndGet();
			this.pinned = null;
			this.pins = List.of();
		}
		// The picked structure and biome stay picked when the seed changes, and the cube shows their places on the new seed.
		if (this.pinned != null && found != null && found != this.pinnedFound) {
			this.loadPins();
		}
		this.preview.setPins(this.pins);
		this.structureList.setHighlighted(this.pinned);
		this.preview.setHighlighted(this.highlighted);
		this.biomeList.setHighlighted(this.highlighted);
		this.faceBiomeList.setHighlighted(this.highlighted);
		this.preview.setMap(found == null ? null : found.map);
		this.preview.setPlaceholder(samplingFailure == null ? Component.translatable("vanadium_worlds.customize.preview.loading") : worldText("search.failed"));
		this.preview.setLoading(samplingFailure == null && !this.searching && (found == null || this.foundSeed != this.seed || !sameMap(this.settings, this.foundSettings)));
		int[] depths = this.settings.layerDepths();
		this.preview.setLayers(CubePlanetMath.getRadiusBlocks(this.settings.diameterChunks()), depths[0], depths[1]);
		this.biomeList.setPresent(found == null ? null : found.biomes);
		this.faceBiomeList.setPresent(found == null ? null : found.map.presentOnFace.get(SeamLayout.indexOf(this.editedFace)));
		this.structureList.setPresent(found == null ? null : found.structures);
		int biomes = this.biomeSource.possibleBiomes().size();
		int structures = this.structureCandidates.size();
		this.faceBiomeList.setTitle(Component.translatable("vanadium_worlds.customize.face.editing",
			Component.translatable("vanadium_worlds.customize.face." + this.editedFace.getSerializedName())));
		this.biomeList.setTitle(found == null
			? Component.translatable("vanadium_worlds.customize.biomes")
			: Component.translatable("vanadium_worlds.customize.biomes.count", this.biomeSource.possibleBiomes().stream().filter(found.biomes::contains).count(), biomes));
		this.structureList.setDisabled(this.structuresOff());
		this.structureList.setTitle(this.structuresOff()
			? Component.translatable("vanadium_worlds.customize.structures.off")
			: found == null
			? Component.translatable("vanadium_worlds.customize.structures")
			: Component.translatable("vanadium_worlds.customize.structures.count", found.structures.size() + 1, structures + 1));
	}

	/** The climate row shows the climate of the settings, which a preset can change. */
	private void refreshClimateButton() {
		this.climateButton.setMessage(Component.translatable("vanadium_worlds.customize.climate.mode." + this.settings.climate().getSerializedName()));
		this.temperatureSlider.show(this.settings.temperature());
		this.humiditySlider.show(this.settings.humidity());
		this.landSlider.show(this.settings.land());
		int[] depths = settings.layerDepths();
		for (int i = 0; i < depthSliders.length; i++) if (depthSliders[i] != null) depthSliders[i].show(depths[i]);
		this.preview.setSelectedFace(panel == Panel.WORLD && worldPage == WorldPage.FACES ? this.editedFace : null);
		FlatLayers flat = this.settings.flat().orElse(null);
		// A flat cube has no sea for the land setting to move.
		this.landSlider.active = flat == null;
		this.terrainButton.setMessage(Component.translatable(flat == null ? "vanadium_worlds.customize.terrain.normal" : "vanadium_worlds.customize.terrain.flat"));
		for (int i = 0; i < this.bandButtons.length; i++) {
			if (flat != null) {
				this.bandButtons[i].show(flat.band(i));
			}
		}
		this.preview.setFlat(flat);
		this.layers.setIcon(flat == null ? PICKAXE_ICON : FLAT_PICKAXE_ICON);
	}

	/** A slider for a climate shift, from {@link CubeSettings#MIN_CLIMATE_SHIFT} to {@link CubeSettings#MAX_CLIMATE_SHIFT}. */
	private static final class ClimateSlider extends AbstractSliderButton {
		private static final int RANGE = CubeSettings.MAX_CLIMATE_SHIFT - CubeSettings.MIN_CLIMATE_SHIFT;
		private final String key;
		private final IntConsumer onChange;
		private int current;

		ClimateSlider(String key, IntConsumer onChange) {
			super(0, 0, 100, 20, Component.empty(), 0.5);
			this.key = key;
			this.onChange = onChange;
			this.updateMessage();
		}

		/** Shows a shift without calling back, for a change that came from elsewhere. */
		void show(int shift) {
			this.current = shift;
			this.value = (double) (shift - CubeSettings.MIN_CLIMATE_SHIFT) / RANGE;
			this.updateMessage();
		}

		@Override
		protected void updateMessage() {
			this.setMessage(Component.translatable(this.key, this.current == 0
				? Component.translatable("vanadium_worlds.customize.climate.normal")
				: Component.literal(String.format(Locale.ROOT, "%+d%%", this.current))));
		}

		@Override
		protected void applyValue() {
			int shift = Math.round((float) (CubeSettings.MIN_CLIMATE_SHIFT + this.value * RANGE) / CLIMATE_STEP) * CLIMATE_STEP;
			if (shift != this.current) {
				this.current = shift;
				this.onChange.accept(shift);
			}
		}
	}

	/** The colors of the biomes of a face, for the marks under its label. A face of every biome has none. */
	private int[] faceColors(Direction face) {
		return this.settings.faceBiomes().getOrDefault(face, List.of()).stream()
			.flatMap(key -> this.biomeSource.possibleBiomes().stream().filter(biome -> biome.is(key)))
			.mapToInt(BiomeColors::color).toArray();
	}

	/** Clicking a selected face retains its editing target. Face choices affect surface biomes only. */
	private void editFace(@Nullable Direction face) {
		if (face == null) return;
		enterWorld();
		worldPage = WorldPage.FACES;
		fieldOffset = 0;
		configureFace(face);
		rebuild();
	}

	private void configureFace(Direction face) {
		this.editedFace = face;
		this.editedBiomes.clear();
		List<ResourceKey<Biome>> keys = this.settings.faceBiomes().getOrDefault(face, List.of());
		this.biomeSource.possibleBiomes().stream().filter(biome -> biome.unwrapKey().filter(keys::contains).isPresent()).forEach(this.editedBiomes::add);
		this.refreshClimateButton();
		this.showFound();
	}

	private void storeFaceBiomes() {
		Map<Direction, List<ResourceKey<Biome>>> faces = new EnumMap<>(Direction.class);
		faces.putAll(this.settings.faceBiomes());
		List<ResourceKey<Biome>> keys = this.editedBiomes.stream().flatMap(biome -> biome.unwrapKey().stream())
			.sorted(Comparator.comparing(key -> key.identifier().toString())).toList();
		if (keys.isEmpty()) {
			faces.remove(this.editedFace);
		} else {
			faces.put(this.editedFace, keys);
		}
		this.settings = this.settings.withFaceBiomes(faces);
		this.refresh();
	}

	private Component searchStatus() {
		if (samplingFailure != null) return worldText("search.failed");
		SearchStats stats = this.stats;
		if (searching && stats != null) {
			if (stats.finished().get()) return worldText("search.checking");
			return worldText("search.progress", Math.max(0, stats.best().get().score()), stats.total(), stats.tried().get());
		}
		if (searchOutcome != null) return searchOutcome;
		if (!requirementsPage()) return worldText("search.criteria");
		return worldText("requirements", requiredBiomes.size(), structuresOff() ? 0 : requiredStructures.size());
	}

	private void refreshSearchButton() {
		Component label = samplingFailure != null ? worldText("preview.retry") : searching ? worldText("search.stop")
			: Component.translatable("vanadium_worlds.customize.search");
		this.searchButton.setMessage(label);
		this.searchButton.setTooltip(Tooltip.create(worldText(
			samplingFailure != null ? "preview.retry.help" : searching ? "search.stop.help" :
				activeWorld.equals("home") ? "search.help" : "search.planet.help")));
	}

	private static Component structureName(ResourceKey<StructureSet> key) {
		String translationKey = "vanadium_worlds.customize.structure." + key.identifier().getPath();
		if (Language.getInstance().has(translationKey)) {
			return Component.translatable(translationKey);
		}
		StringBuilder name = new StringBuilder();
		for (String word : key.identifier().getPath().split("_")) {
			name.append(name.isEmpty() ? "" : " ").append(word.substring(0, 1).toUpperCase(Locale.ROOT)).append(word.substring(1));
		}
		return Component.literal(name.toString());
	}

	private void applySettings() {
		var home = editor.world("home");
		this.parent.getUiState().setSeed(home.effectiveSeedText());
		CubeSettings settings = home.settings();
		var planets = editor.planetSettings();
		this.parent.getUiState().updateDimensions((registryAccess, dimensions) -> {
			ChunkGenerator old = dimensions.overworld();
			if (!(old instanceof NoiseBasedChunkGenerator noise)) {
				return dimensions;
			}
			NoiseBasedChunkGenerator generator = new NoiseBasedChunkGenerator(noise.getBiomeSource(), noise.generatorSettings());
			((CubeSettings.Holder) (Object) generator).vanadium$setSettings(settings);
			((CubeSettings.Holder) (Object) generator).vanadium$setPlanetWorlds(planets);
			((SystemDefinition.Holder) (Object) generator).vanadium$setSolarSystem(editor.definition());
			Holder<DimensionType> type = dimensions.get(LevelStem.OVERWORLD).orElseThrow().type();
			// A core deeper than the default column needs the dimension type with a deeper column.
			if (VanadiumMod.isCubeOverworld(type)) {
				type = registryAccess.lookupOrThrow(Registries.DIMENSION_TYPE).getOrThrow(VanadiumMod.cubeOverworldType(settings.columnMinY()));
			}
			return new WorldDimensions(WorldDimensions.withOverworld(dimensions.dimensions(), type, generator));
		});
	}

	@Override
	public void removed() {
		// Stops a search or sampling that runs. The screen samples again when it comes back.
		this.task.incrementAndGet();
		this.pinTask.incrementAndGet();
		this.searching = false;
		this.pinnedFound = null;
		super.removed();
	}

	/** The counts of one search, which its threads update. Rates are the share of the tried seeds that had the item. */
	private record SearchStats(
		int total, Map<Holder<Biome>, AtomicInteger> biomeHits, Map<ResourceKey<StructureSet>, AtomicInteger> structureHits,
		AtomicInteger tried, AtomicInteger structuresChecked, AtomicReference<Best> best, AtomicBoolean finished
	) {
		/** The most required items that one seed had. Score -1 is no seed yet. */
		record Best(int score, long seed) {
		}

		static SearchStats of(Set<Holder<Biome>> biomes, Set<ResourceKey<StructureSet>> structures) {
			Map<Holder<Biome>, AtomicInteger> biomeHits = new ConcurrentHashMap<>();
			biomes.forEach(biome -> biomeHits.put(biome, new AtomicInteger()));
			Map<ResourceKey<StructureSet>, AtomicInteger> structureHits = new ConcurrentHashMap<>();
			structures.forEach(key -> structureHits.put(key, new AtomicInteger()));
			return new SearchStats(biomes.size() + structures.size(), biomeHits, structureHits, new AtomicInteger(), new AtomicInteger(),
				new AtomicReference<>(new Best(-1, 0L)), new AtomicBoolean());
		}

		void offer(int score, long seed) {
			this.best.accumulateAndGet(new Best(score, seed), (old, now) -> now.score() > old.score() ? now : old);
		}

		double biomeRate(Holder<Biome> biome) {
			return rate(this.biomeHits.get(biome), this.tried.get());
		}

		double structureRate(ResourceKey<StructureSet> key) {
			return rate(this.structureHits.get(key), this.structuresChecked.get());
		}

		private static double rate(@Nullable AtomicInteger hits, int seeds) {
			return hits == null || seeds < MIN_RATE_SAMPLES ? -1.0 : (double) hits.get() / seeds;
		}
	}

	/**
	 * A set of required biomes and structures, and a climate: the shifts, the pattern and the biomes of each face. A
	 * preset that the player saves has the name that the player gave it.
	 */
	record Preset(
		Component name, Item icon, Set<Identifier> biomes, Set<Identifier> structures, int temperature, int humidity, int land,
		CubeSettings.ClimateMode climate, Map<Direction, List<ResourceKey<Biome>>> faceBiomes
	) {
		static final Item SAVED_ICON = Items.FILLED_MAP;

		/** A saved preset, and the share code of the Presets screen. */
		static final Codec<Preset> CODEC = RecordCodecBuilder.create(i -> i.group(
			Codec.STRING.optionalFieldOf("name", "").forGetter(preset -> preset.name.getString()),
			Identifier.CODEC.listOf().optionalFieldOf("biomes", List.of()).forGetter(preset -> List.copyOf(preset.biomes)),
			Identifier.CODEC.listOf().optionalFieldOf("structures", List.of()).forGetter(preset -> List.copyOf(preset.structures)),
			CubeSettings.CLIMATE_SHIFT_CODEC.optionalFieldOf("temperature", 0).forGetter(Preset::temperature),
			CubeSettings.CLIMATE_SHIFT_CODEC.optionalFieldOf("humidity", 0).forGetter(Preset::humidity),
			CubeSettings.CLIMATE_SHIFT_CODEC.optionalFieldOf("land", 0).forGetter(Preset::land),
			CubeSettings.ClimateMode.CODEC.optionalFieldOf("climate", CubeSettings.ClimateMode.EVEN).forGetter(Preset::climate),
			CubeSettings.FACE_BIOMES_CODEC.optionalFieldOf("face_biomes", Map.of()).forGetter(Preset::faceBiomes)
		).apply(i, (name, biomes, structures, temperature, humidity, land, climate, faceBiomes) -> new Preset(
			Component.literal(name), SAVED_ICON, Set.copyOf(biomes), Set.copyOf(structures), temperature, humidity, land, climate, faceBiomes
		)));

		Preset {
			faceBiomes = Map.copyOf(faceBiomes);
		}

		boolean matches(Preset other) {
			return temperature == other.temperature && humidity == other.humidity && land == other.land && climate == other.climate
				&& biomes.equals(other.biomes) && structures.equals(other.structures) && faceBiomes.equals(other.faceBiomes);
		}

		static Preset of(String key, Item icon, List<String> biomes, List<String> structures) {
			return builtIn(key, icon, biomes, structures, 0, 0, 0, CubeSettings.ClimateMode.EVEN, Map.of());
		}

		/** A preset that sets how much of the cube is land, see {@link CubeSettings#land}. */
		static Preset land(String key, Item icon, int land) {
			return builtIn(key, icon, List.of(), List.of(), 0, 0, land, CubeSettings.ClimateMode.EVEN, Map.of());
		}

		/** A preset that shifts the climate, in hundredths of its range, so that the biomes are common. */
		static Preset planet(String key, Item icon, int temperature, int humidity, List<String> biomes) {
			return builtIn(key, icon, biomes, List.of(), temperature, humidity, 0, CubeSettings.ClimateMode.EVEN, Map.of());
		}

		/** A preset that gives faces their own biomes. */
		static Preset faces(String key, Item icon, CubeSettings.ClimateMode climate, Map<Direction, List<String>> faces) {
			Map<Direction, List<ResourceKey<Biome>>> faceBiomes = new EnumMap<>(Direction.class);
			faces.forEach((face, paths) -> faceBiomes.put(face, paths.stream()
				.map(path -> ResourceKey.create(Registries.BIOME, Identifier.withDefaultNamespace(path))).toList()));
			return builtIn(key, icon, List.of(), List.of(), 0, 0, 0, climate, faceBiomes);
		}

		private static Preset builtIn(
			String key, Item icon, List<String> biomes, List<String> structures, int temperature, int humidity, int land,
			CubeSettings.ClimateMode climate, Map<Direction, List<ResourceKey<Biome>>> faceBiomes
		) {
			return new Preset(
				Component.translatable("vanadium_worlds.customize.preset." + key), icon,
				ids(biomes), ids(structures), temperature, humidity, land, climate, faceBiomes
			);
		}

		private static Set<Identifier> ids(List<String> paths) {
			return Set.copyOf(paths.stream().map(Identifier::withDefaultNamespace).toList());
		}

		Preset named(String name) {
			return new Preset(Component.literal(name), this.icon, this.biomes, this.structures, this.temperature, this.humidity, this.land, this.climate, this.faceBiomes);
		}
	}
}
