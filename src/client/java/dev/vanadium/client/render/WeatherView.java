package dev.vanadium.client.render;

import dev.vanadium.network.CubeNetworking;
import dev.vanadium.weather.WeatherGrid;
import dev.vanadium.weather.WeatherModel;
import dev.vanadium.weather.WeatherWorld;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/** Interpolated server snapshots are shared by CPU precipitation, native clouds and every shader view. */
public final class WeatherView {
	public static final Identifier TEXTURE = Identifier.fromNamespaceAndPath("vanadium_worlds", "dynamic/weather");
	private static final class State {
		WeatherGrid.Snapshot previous, target;
		long receivedTick, age;
		boolean cycling, dirty;
	}
	private static final java.util.Map<String, State> states = new java.util.HashMap<>();
	private static String uploaded;
	private static DynamicTexture texture;
	private static long clientTicks;
	private static int revision;
	private WeatherView() {}

	public static void init() {
		WeatherWorld.client(new WeatherWorld.Client() {
			@Override public WeatherGrid.Sample sample(Level level, Vec3 p) {
				var layout = dev.vanadium.terrain.TerrainPoint.layout(level);
				return WeatherView.sample(layout == null ? null : states.get(layout.body.id()), p);
			}
			@Override public Vec3 camera(Level level) {
				var camera = Minecraft.getInstance().gameRenderer.mainCamera();
				return camera.position();
			}
		});
		net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents.END_CLIENT_TICK.register(client -> {
			if (client.level != null && !client.isPaused() && !client.level.tickRateManager().isFrozen()) clientTicks++;
		});
	}
	public static void receive(CubeNetworking.RegionalWeatherPayload packet) {
		WeatherGrid.Snapshot next = WeatherGrid.Snapshot.decode(packet.data());
		var state = states.computeIfAbsent(packet.body(), key -> new State());
		state.previous = state.target == null ? next : WeatherGrid.Snapshot.mix(state.previous, state.target, blend(state));
		state.target = next;
		state.receivedTick = clientTicks;
		state.age = packet.age();
		state.cycling = packet.cycling();
		state.dirty = true;
		revision++;
	}
	private static State state() { return states.get(CelestialView.atmosphereBody().id()); }
	public static boolean active() { return state() != null; }
	public static int revision() { return revision; }
	private static float partial() {
		return Minecraft.getInstance().level == null ? 0 : Minecraft.getInstance().getDeltaTracker().getGameTimeDeltaPartialTick(true);
	}
	private static float blend(State state) { return Math.clamp((clientTicks - state.receivedTick + partial()) / WeatherModel.SYNC, 0, 1); }
	public static float blend() { return state() == null ? 1 : blend(state()); }
	public static double seconds() {
		var state = state();
		return state == null ? 0 : (state.age + (state.cycling ? Math.min(WeatherModel.SYNC * 2, clientTicks - state.receivedTick + partial()) : 0)) / 20.0;
	}
	public static WeatherGrid.Sample sample(Vec3 p) {
		return sample(state(), p);
	}
	private static WeatherGrid.Sample sample(State state, Vec3 p) {
		if (state == null) return WeatherGrid.Sample.CLEAR;
		var a = state.previous.sample(p); var b = state.target.sample(p); float t = blend(state);
		return new WeatherGrid.Sample(mix(a.low(), b.low(), t), mix(a.middle(), b.middle(), t), mix(a.high(), b.high(), t),
			mix(a.rain(), b.rain(), t), mix(a.storm(), b.storm(), t), mix(a.humidity(), b.humidity(), t),
			mix(a.temperature(), b.temperature(), t), mix(a.uplift(), b.uplift(), t));
	}
	private static float mix(float a, float b, float t) { return a + (b - a) * t; }
	public static void prepare() {
		var state = state();
		String body = CelestialView.atmosphereBody().id();
		if (state == null || !state.dirty && body.equals(uploaded)) return;
		if (texture == null) {
			texture = new DynamicTexture(() -> "Regional weather snapshots", 6 * WeatherGrid.SIDE, 4 * WeatherGrid.SIDE, false);
			Minecraft.getInstance().getTextureManager().register(TEXTURE, texture);
		}
		for (int frame = 0; frame < 2; frame++) {
			float[] values = (frame == 0 ? state.previous : state.target).values;
			for (int face = 0; face < 6; face++) for (int z = 0; z < WeatherGrid.SIDE; z++) for (int x = 0; x < WeatherGrid.SIDE; x++) {
				int offset = WeatherGrid.index(face, x, z) * 8;
				for (int layer = 0; layer < 2; layer++) {
					int p = offset + layer * 4;
					int rgba = Math.round(values[p + 3] * 255) << 24 | Math.round(values[p] * 255) << 16
						| Math.round(values[p + 1] * 255) << 8 | Math.round(values[p + 2] * 255);
					texture.getPixels().setPixel(face * WeatherGrid.SIDE + x, (frame * 2 + layer) * WeatherGrid.SIDE + z, rgba);
				}
			}
		}
		texture.upload();
		state.dirty = false; uploaded = body;
	}
	public static void clear() {
		states.clear(); clientTicks = 0; uploaded = null; revision++;
		if (texture != null) Minecraft.getInstance().getTextureManager().release(TEXTURE);
		texture = null;
	}
}
