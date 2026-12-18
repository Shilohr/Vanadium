package dev.vanadium.weather;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import dev.vanadium.cube.SeamLayout;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;

/** The weather lives in its own saved-data file; old worlds acquire it without changing terrain or clocks. */
public final class WeatherState extends SavedData {
	private static final Codec<WeatherState> CODEC = Codec.BYTE_BUFFER.comapFlatMap(bytes -> {
		try { return DataResult.success(new WeatherState(WeatherModel.load(bytes))); }
		catch (IllegalArgumentException e) { return DataResult.error(e::getMessage); }
	}, state -> state.model.save()).fieldOf("regional_weather_v1").codec();
	public final WeatherModel model;
	private WeatherState(WeatherModel model) { this.model = model; }
	public static WeatherState of(ServerLevel level) {
		SeamLayout layout = SeamLayout.of(level);
		return level.getDataStorage().computeIfAbsent(new SavedDataType<>(
			Identifier.fromNamespaceAndPath("vanadium_worlds", "weather"),
			() -> new WeatherState(new WeatherModel(layout.radius, layout.edgeRounding(), level.getSeed())), CODEC, null));
	}
}
