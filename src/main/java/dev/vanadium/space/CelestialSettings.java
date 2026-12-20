package dev.vanadium.space;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dev.vanadium.cube.SeamLayout;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;
import java.util.Optional;

/** World-owned dimensions and periods; the vanilla overworld clock is the saved epoch. */
public final class CelestialSettings extends SavedData {
	public static final Codec<CelestialSettings> CODEC = RecordCodecBuilder.create(i -> i.group(
		Codec.intRange(15, 500000).fieldOf("planet_radius").forGetter(s -> s.system.planetRadius),
		Codec.intRange(2, 499999).fieldOf("planet_rounding").forGetter(s -> s.system.planetRounding),
		Codec.LONG.fieldOf("seed").forGetter(s -> s.system.seed),
		Codec.doubleRange(32, 1000000).optionalFieldOf("year_days", 96.0).forGetter(s -> s.system.yearDays),
		Codec.doubleRange(2, 8).optionalFieldOf("phase_days", 8.0).forGetter(s -> s.system.phaseDays),
		LunarOrbit.CODEC.optionalFieldOf("moon").forGetter(s -> Optional.of(s.system.moonOrbit())),
		// Existing ephemerides must keep their phase at the saved clock tick.
		Codec.intRange(1, 2).optionalFieldOf("rotation_period_scale", 1).forGetter(s -> s.system.rotationPeriodScale)
	).apply(i, CelestialSettings::new));

	public CelestialSystem system;

	CelestialSettings(int radius, int rounding, long seed, double year, double phases) {
		system = new CelestialSystem(radius, rounding, seed, year, phases, LunarOrbit.fit(radius, rounding),
			CelestialSystem.DEFAULT_ROTATION_PERIOD_SCALE);
	}

	private CelestialSettings(int radius, int rounding, long seed, double year, double phases, Optional<LunarOrbit> moon,
			int rotationPeriodScale) {
		system = new CelestialSystem(radius, rounding, seed, year, phases,
			moon.orElseGet(() -> LunarOrbit.legacy(radius, rounding)), rotationPeriodScale);
	}

	public void setYearDays(double yearDays) {
		system = new CelestialSystem(system.planetRadius, system.planetRounding, system.seed, yearDays, system.phaseDays,
			system.moonOrbit(), system.rotationPeriodScale);
		setDirty();
	}

	public static CelestialSettings of(ServerLevel overworld) {
		SeamLayout layout = SeamLayout.of(overworld);
		SavedDataType<CelestialSettings> type = new SavedDataType<>(Identifier.fromNamespaceAndPath("vanadium_worlds", "celestial"),
			() -> new CelestialSettings(layout.radius, layout.edgeRounding(), overworld.getSeed(), 96, 8), CODEC, null);
		CelestialSettings settings = overworld.getDataStorage().computeIfAbsent(type);
		settings.setDirty();
		return settings;
	}
}
