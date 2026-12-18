package dev.vanadium.weather;

import dev.vanadium.cube.SeamLayout;
import dev.vanadium.network.CubeNetworking;
import dev.vanadium.space.CelestialWorld;
import dev.vanadium.space.PlanetAtmosphere;
import dev.vanadium.time.CubeTime;
import dev.vanadium.terrain.TerrainPoint;
import dev.vanadium.terrain.TerrainStorage;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.attribute.EnvironmentAttribute;
import net.minecraft.world.attribute.EnvironmentAttributeSystem;
import net.minecraft.world.attribute.WeatherAttributes;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.phys.Vec3;

/** Server authority, spatial gameplay queries and a client bridge without client classes on a dedicated server. */
public final class WeatherWorld {
	private static final ThreadLocal<ServerLevel> COMMAND_TARGET = new ThreadLocal<>();
	private static final Map<ServerLevel, WeatherWorld> WORLDS = new IdentityHashMap<>();
	private static final ThreadLocal<Context> CONTEXT = new ThreadLocal<>();
	private record Context(Level level, Vec3 position) {}
	public interface Client {
		WeatherGrid.Sample sample(Level level, Vec3 planet);
		Vec3 camera(Level level);
	}
	private static Client client;
	private final WeatherState saved;
	private WeatherGrid.Snapshot snapshot;
	private float maximumRain, maximumStorm;
	private final ExecutorService survey;

	private WeatherWorld(ServerLevel level) {
		saved = WeatherState.of(level);
		refresh();
		if (saved.model.mapped) { survey = null; return; }
		survey = Executors.newSingleThreadExecutor(task -> {
			Thread thread = new Thread(task, "Vanadium weather geography");
			thread.setDaemon(true); thread.setPriority(Thread.NORM_PRIORITY - 1);
			return thread;
		});
		survey.execute(() -> {
			try {
				float[] map = WeatherGeography.sample(level);
				level.getServer().execute(() -> {
					if (WORLDS.get(level) != this) return;
					saved.model.geography(map);
					saved.setDirty();
				});
			} catch (java.util.concurrent.CancellationException ignored) {
			} catch (Exception e) { org.slf4j.LoggerFactory.getLogger("vanadium").error("Regional weather geography failed", e); }
			finally { survey.shutdown(); }
		});
	}

	public static boolean active(Level level) {
		SeamLayout layout = TerrainPoint.layout(level);
		return layout != null && !layout.nether;
	}
	public static void client(Client bridge) { client = bridge; }
	private static WeatherWorld of(ServerLevel level) { return WORLDS.computeIfAbsent(TerrainStorage.terrainLevel(level), WeatherWorld::new); }
	public static WeatherModel model(ServerLevel level) { return of(level).saved.model; }

	public static void stop(net.minecraft.server.MinecraftServer server) {
		WORLDS.entrySet().removeIf(entry -> {
			if (entry.getKey().getServer() != server) return false;
			if (entry.getValue().survey != null) entry.getValue().survey.shutdownNow();
			return true;
		});
	}

	public static void tick(ServerLevel level) {
		tickRegionalCycle(level);
	}

	/** All cube terrain uses regional weather, but only its active atmospheric owner advances the model. */
	public static boolean tickRegionalCycle(ServerLevel level) {
		var owner = TerrainStorage.terrainLevel(level);
		var layout = SeamLayout.of(owner);
		if (layout == null || layout.nether) return false;
		if (level != owner || !layout.atmosphere || dev.vanadium.space.SolarWorld.retired(level)) return true;
		WeatherWorld world = of(level);
		boolean cycling = level.getGameRules().get(GameRules.ADVANCE_WEATHER);
		Vec3 sun = CubeTime.sunDirection(level, Vec3.ZERO, CelestialWorld.ticks(level));
		world.saved.model.tick(cycling, sun);
		world.saved.setDirty();
		if (level.getGameTime() % WeatherModel.STEP == 0) world.refresh();
		if (level.getGameTime() % WeatherModel.SYNC == 0) {
			var payload = payload(level);
			for (var player : level.getServer().getPlayerList().getPlayers()) ServerPlayNetworking.send(player, payload);
		}
		return true;
	}

	private void refresh() {
		snapshot = saved.model.snapshot();
		maximumRain = maximumStorm = 0;
		for (int i = 0; i < WeatherGrid.COUNT; i++) {
			maximumRain = Math.max(maximumRain, snapshot.values[i * 8 + 3]);
			maximumStorm = Math.max(maximumStorm, snapshot.values[i * 8 + 4]);
		}
	}

	public static CubeNetworking.RegionalWeatherPayload payload(ServerLevel level) {
		level = TerrainStorage.terrainLevel(level);
		WeatherWorld world = of(level);
		return new CubeNetworking.RegionalWeatherPayload(SeamLayout.of(level).body.id(), world.saved.model.age, level.getGameRules().get(GameRules.ADVANCE_WEATHER),
			world.snapshot.encode());
	}

	public static void override(net.minecraft.server.MinecraftServer server, int clearTicks, int rainTicks, boolean rain, boolean thunder) {
		ServerLevel level = commandTarget(server, COMMAND_TARGET.get());
		if (level == null) return;
		WeatherWorld w = of(level);
		w.saved.model.override(rain ? thunder ? 2 : 1 : 0, Math.max(1, rain ? rainTicks : clearTicks));
		w.saved.setDirty();
	}

	/** Players/command blocks target their atmospheric body; airless/console callers use home,
	 * or the largest surviving atmosphere after home retirement. Ties use stable body IDs. */
	public static ServerLevel commandTarget(net.minecraft.server.MinecraftServer server, ServerLevel source) {
		if (source != null) source = TerrainStorage.terrainLevel(source);
		if (commandAtmosphere(source)) return source;
		if (commandAtmosphere(server.overworld())) return server.overworld();
		var world = dev.vanadium.space.SolarWorld.of(server);
		if (world == null) return null;
		return world.simulation().bodies().stream().filter(b -> b.definition.landable() && b.definition.atmosphere())
			.sorted(java.util.Comparator.<dev.vanadium.space.simulation.OrbitalBody>comparingDouble(b -> -b.mass()).thenComparing(b -> b.id()))
			.map(b -> world.ensureLevel(b.id())).findFirst().orElse(null);
	}

	private static boolean commandAtmosphere(ServerLevel level) {
		return level != null && active(level) && SeamLayout.of(level).atmosphere && !dev.vanadium.space.SolarWorld.retired(level);
	}

	public static void withCommandTarget(ServerLevel level, Runnable command) {
		var previous = COMMAND_TARGET.get();
		COMMAND_TARGET.set(level);
		try { command.run(); }
		finally { if (previous == null) COMMAND_TARGET.remove(); else COMMAND_TARGET.set(previous); }
	}

	public static WeatherGrid.Sample atPosition(Level level, Vec3 storage) {
		return sample(level, TerrainPoint.at(level, storage));
	}

	private static WeatherGrid.Sample sample(Level level, TerrainPoint point) {
		if (point == null || point.layout().nether || !point.layout().atmosphere) return WeatherGrid.Sample.CLEAR;
		var layout = point.layout();
		Vec3 p = WeatherGrid.foot(point.local(), layout.radius, layout.edgeRounding());
		return level instanceof ServerLevel server ? of(server).snapshot.sample(p)
			: client == null ? WeatherGrid.Sample.CLEAR : client.sample(level, p);
	}

	public static float rainAt(Level level, Vec3 pos) {
		return precipitation(level, pos).rain;
	}

	private record Precipitation(float rain, float thunder) {
		static final Precipitation DRY = new Precipitation(0, 0);
	}

	private static Precipitation precipitation(Level level, Vec3 pos) {
		var point = TerrainPoint.at(level, pos);
		var weather = sample(level, point);
		if (weather.rain() == 0) return Precipitation.DRY;
		var layout = point.layout();
		double height = WeatherGrid.altitude(point.local(), layout.radius, layout.edgeRounding());
		float envelope = 1 - WeatherGrid.smooth(0.3 * PlanetAtmosphere.weatherHeight(layout.radius),
			0.5 * PlanetAtmosphere.weatherHeight(layout.radius), height);
		float rain = weather.rain() * envelope;
		// A convective core uses vanilla's >0.9 thunder threshold, while surrounding cloud remains quiet.
		float core = WeatherGrid.smooth(0.25, 0.65, weather.storm()) * WeatherGrid.smooth(0.05, 0.3, weather.rain());
		return new Precipitation(rain, weather.rain() < 1e-6 ? 0 : core * rain / weather.rain());
	}

	public static float rain(Level level) {
		Context c = CONTEXT.get();
		if (c != null && c.level == level) return rainAt(level, c.position);
		if (level instanceof ServerLevel server) return !TerrainPoint.layout(level).atmosphere ? 0 : of(server).maximumRain;
		return client == null ? 0 : rainAt(level, client.camera(level));
	}
	public static float thunder(Level level) {
		Context c = CONTEXT.get();
		if (c != null && c.level == level) return thunderAt(level, c.position);
		if (level instanceof ServerLevel server) return !TerrainPoint.layout(level).atmosphere ? 0
			: WeatherGrid.smooth(0.25, 0.65, of(server).maximumStorm) * WeatherGrid.smooth(0.05, 0.3, of(server).maximumRain);
		return client == null ? 0 : thunderAt(level, client.camera(level));
	}
	public static float thunderAt(Level level, Vec3 pos) {
		return precipitation(level, pos).thunder;
	}
	public static <T> T at(Level level, Vec3 pos, Supplier<T> action) {
		Context previous = CONTEXT.get();
		CONTEXT.set(new Context(level, pos));
		try { return action.get(); }
		finally { if (previous == null) CONTEXT.remove(); else CONTEXT.set(previous); }
	}

	public static void addLayers(EnvironmentAttributeSystem.Builder builder, Level level) {
		java.util.Set<EnvironmentAttribute<?>> attributes = new java.util.HashSet<>(WeatherAttributes.RAIN.keySet());
		attributes.addAll(WeatherAttributes.THUNDER.keySet());
		for (var attribute : attributes) addLayer(builder, level, attribute);
	}
	private static <V> void addLayer(EnvironmentAttributeSystem.Builder builder, Level level, EnvironmentAttribute<V> attribute) {
		if (attribute.isPositional()) builder.addPositionalLayer(attribute, (base, pos, interpolator) ->
			at(level, pos, () -> {
				var weather = precipitation(level, pos);
				return apply(attribute, base, weather.rain, weather.thunder);
			}));
		else builder.addTimeBasedLayer(attribute, (base, tick) -> apply(attribute, base, level.getRainLevel(1), level.getThunderLevel(1)));
	}
	private static <V> V apply(EnvironmentAttribute<V> attribute, V value, float rain, float thunder) {
		var r = WeatherAttributes.RAIN.get(attribute);
		var t = WeatherAttributes.THUNDER.get(attribute);
		thunder = Math.min(rain, thunder);
		if (r != null && rain > thunder) value = attribute.type().stateChangeLerp().apply(rain - thunder, value, r.applyModifier(value));
		if (t != null && thunder > 0) value = attribute.type().stateChangeLerp().apply(thunder, value, t.applyModifier(value));
		return value;
	}
}
