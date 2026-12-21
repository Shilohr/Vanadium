package dev.vanadium.time;

import dev.vanadium.VanadiumMod;
import dev.vanadium.mixin.time.AttributeTrackSamplerAccessor;
import dev.vanadium.cube.SeamLayout;
import dev.vanadium.space.CelestialSystem;
import dev.vanadium.space.CelestialWorld;
import dev.vanadium.terrain.TerrainPoint;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import net.minecraft.core.Holder;
import net.minecraft.util.Mth;
import net.minecraft.world.attribute.EnvironmentAttribute;
import net.minecraft.world.attribute.EnvironmentAttributeSystem;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.attribute.WeatherAttributes;
import net.minecraft.world.clock.ClockManager;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.timeline.Timeline;
import org.joml.Matrix3f;

import java.util.function.Supplier;

/**
 * Body-local solar time from the shared ephemeris. Each position samples vanilla timelines at its own solar phase,
 * so sky brightness, mobs and beds agree with the physical sun. The 24,000-tick timeline describes a complete
 * lighting cycle regardless of how many shared ticks the body takes to turn.
 */
public final class CubeTime {
	public static final int DAY_TICKS = 24000;
	private static final int NOON = 6000;
	/**
	 * Over this many blocks before an edge, the local time blends toward the time of the neighbor face. It is half way
	 * at the diagonal, where the camera crosses, so the sky has no step there.
	 */
	public static final int EDGE_BLEND = SeamLayout.EDGE_BLEND;
	/** Local times closer than this share one sky darkening value per tick. */
	private static final int DARKEN_STEP = 20;

	// The sun moves from U toward V in the plane normal to the axis. U is where the sun stands at noon on UP.
	private static final double[] U = {-1.0 / Math.sqrt(6.0), 2.0 / Math.sqrt(6.0), -1.0 / Math.sqrt(6.0)};
	private static final double[] V = {-1.0 / Math.sqrt(2.0), 0.0, 1.0 / Math.sqrt(2.0)};

	private CubeTime() {}

	/**
	 * Ticks to add to the clock for the local time at a storage position. The time follows the direction of the rounded
	 * cube surface under the position, which is the face normal except near the edges.
	 */
	public static int offsetTicks(SeamLayout layout, double x, double y, double z) {
		int face = layout.regionOfX(Mth.floor(x));
		double[] e = surfaceNormal(layout, x, y, z);
		double ex = e[0], ey = e[1], ez = e[2];
		int[] m = layout.rotation(face);
		double nx = m[0] * ex + m[1] * ey + m[2] * ez;
		double ny = m[3] * ex + m[4] * ey + m[5] * ez;
		double nz = m[6] * ex + m[7] * ey + m[8] * ez;
		double phase = Math.atan2(nx * V[0] + ny * V[1] + nz * V[2], nx * U[0] + ny * U[1] + nz * U[2]);
		return (int) Math.round(-phase / (2.0 * Math.PI) * DAY_TICKS);
	}

	/**
	 * The direction of the rounded cube surface under a position, in the storage frame of the position's face. It is not
	 * normalized. The sun is above the horizon of a position exactly when it is on this side of the plane normal to it.
	 */
	public static double[] surfaceNormal(SeamLayout layout, double x, double y, double z) {
		int face = layout.regionOfX(Mth.floor(x));
		double inner = Math.max(1, layout.radius - EDGE_BLEND);
		// The center of the cube is the center of a block, as in SeamLayout.crossingFace. From the block corner, the two
		// faces of an edge would put it half a block apart, a step of about 25 ticks at each crossing.
		double ex = beyond(x - layout.offsetX(face) - 0.5, inner);
		double ey = beyond(y - layout.centerY - 0.5, inner);
		double ez = beyond(z - 0.5, inner);
		if (ex == 0.0 && ey == 0.0 && ez == 0.0) {
			ey = 1.0;
		}
		return new double[] {ex, ey, ez};
	}

	private static double beyond(double value, double limit) {
		return value - Mth.clamp(value, -limit, limit);
	}

	/** The direction from the cube toward the sun at a clock time, in cube coordinates. */
	public static double[] sunDirection(double ticks) {
		double angle = (ticks - NOON) / DAY_TICKS * 2.0 * Math.PI;
		double[] sun = new double[3];
		for (int i = 0; i < 3; i++) {
			sun[i] = Math.cos(angle) * U[i] + Math.sin(angle) * V[i];
		}
		return sun;
	}

	public static Vec3 sunDirection(Level level, Vec3 local, double ticks) {
		CelestialSystem system = CelestialWorld.of(level);
		SeamLayout layout = TerrainPoint.layout(level);
		if (system != null && layout != null) return system.sunDirection(CelestialWorld.body(layout), local, ticks);
		double[] sun = sunDirection(ticks);
		return new Vec3(sun[0], sun[1], sun[2]);
	}

	/** The sun and stars use separate frames. Terrain is fixed in these body-local axes. */
	public static Matrix3f celestial(Level level, Vec3 storage, double ticks) {
		SeamLayout layout = SeamLayout.of(level);
		Vec3 sun = sunDirection(level, CelestialWorld.local(layout, storage), ticks);
		CelestialSystem system = CelestialWorld.of(level);
		Vec3 pole = system == null ? CelestialSystem.AXIS : system.axis(layout.body, ticks);
		if (Math.abs(pole.dot(sun)) > 0.999) pole = Math.abs(sun.x) < 0.9 ? new Vec3(1, 0, 0) : new Vec3(0, 0, 1);
		Vec3 side = sun.cross(pole).normalize();
		Vec3 north = side.cross(sun).normalize();
		Matrix3f sky = new Matrix3f((float) side.x, (float) side.y, (float) side.z,
			(float) sun.x, (float) sun.y, (float) sun.z, (float) north.x, (float) north.y, (float) north.z);
		return faceMatrix(layout, storage).transpose().mul(sky);
	}

	public static Matrix3f stars(Level level, Vec3 storage, double ticks) {
		SeamLayout layout = SeamLayout.of(level);
		CelestialSystem system = CelestialWorld.of(level);
		return system == null ? celestial(level, storage, ticks) : faceMatrix(layout, storage).transpose()
			.mul(new Matrix3f().rotation(new org.joml.Quaternionf(system.rotation(CelestialWorld.body(layout), ticks).conjugate())));
	}

	private static Matrix3f faceMatrix(SeamLayout layout, Vec3 storage) {
		int[] m = layout.rotation(layout.regionOfX(Mth.floor(storage.x)));
		return new Matrix3f(m[0], m[3], m[6], m[1], m[4], m[7], m[2], m[5], m[8]);
	}

	/** Vanilla timeline phase from the real solar direction; the poles settle at twilight. */
	public static double localTicks(Level level, Vec3 storage, double ticks) {
		var point = TerrainPoint.at(level, storage);
		return point == null ? ticks : localTicks(level, point, ticks);
	}

	public static Vec3 surfaceNormal(TerrainPoint point) {
		double inner = Math.max(1, point.layout().radius - EDGE_BLEND);
		var p = point.local();
		var n = new Vec3(beyond(p.x, inner), beyond(p.y, inner), beyond(p.z, inner));
		return n.equals(Vec3.ZERO) ? point.layout().faceDown(point.region()).reverse() : n.normalize();
	}

	private static double localTicks(Level level, TerrainPoint point, double ticks) {
		var layout = point.layout();
		CelestialSystem system = CelestialWorld.of(level);
		if (system != null && !system.active(layout.body)) return ticks;
		Vec3 n = surfaceNormal(point);
		Vec3 sun = sunDirection(level, point.local(), ticks);
		Vec3 axis = system == null ? CelestialSystem.AXIS : system.axis(layout.body, ticks);
		double reach = Math.sqrt(Math.max(0, 1 - Math.pow(axis.dot(n), 2)));
		double hour = Math.acos(Math.clamp(sun.dot(n) / Math.max(0.1, reach), -1, 1));
		if (axis.cross(sun).dot(n) > 0) hour = -hour;
		return NOON + hour * DAY_TICKS / (2 * Math.PI);
	}

	private static int offsetAt(Level level, Vec3 storage) {
		var point = TerrainPoint.at(level, storage);
		return point == null ? 0 : (int) Math.round(localTicks(level, point, CelestialWorld.ticks(level)) - CelestialWorld.clockTicks(level) % DAY_TICKS);
	}

	/**
	 * Replaces the timeline layers of vanilla in the cube level with layers that sample the local time. Returns false
	 * for any other level, which keeps the vanilla layers.
	 */
	public static boolean addDynamicLayers(EnvironmentAttributeSystem.Builder builder, Level level) {
		if (!VanadiumMod.isCubeOverworld(level.dimensionTypeRegistration()) && level.dimension() != CelestialWorld.MOON
			&& !level.dimension().identifier().getPath().startsWith("body/")
			&& !(level.dimension().identifier().getNamespace().equals("vanadium_worlds")
				&& level.dimension().identifier().getPath().startsWith("terrain_pages/body/"))) {
			return false;
		}
		State state = new State(level);
		((CubeTimeLevel) level).vanadium$setCubeTime(state);
		ClockManager clocks = level.clockManager();
		level.dimensionType().timelines().forEach(timeline -> {
			Timeline value = ((Holder<Timeline>) timeline).value();
			for (EnvironmentAttribute<?> attribute : value.attributes()) {
				addTrack(builder, state, attribute, value, clocks);
			}
		});
		if (level.canHaveWeather()) {
			dev.vanadium.weather.WeatherWorld.addLayers(builder, level);
		}
		return true;
	}

	@SuppressWarnings("unchecked")
	private static <V, A> void addTrack(
		EnvironmentAttributeSystem.Builder builder, State state, EnvironmentAttribute<V> attribute, Timeline timeline, ClockManager clocks
	) {
		AttributeTrackSamplerAccessor<V, A> track = (AttributeTrackSamplerAccessor<V, A>) (Object) timeline.createTrackSampler(attribute, clocks);
		if (attribute == EnvironmentAttributes.MOON_PHASE) {
			// The moon is one body over the whole cube. With the local time its phase changed where the local day number
			// did, at a crossing of faces, so it takes the clock of the world.
			builder.addTimeBasedLayer(attribute, (base, cacheTickId) ->
				track.vanadium$modifier().apply(base, track.vanadium$argumentSampler().sample(clocks.getInstance(track.vanadium$clock()).totalTicks())));
		} else if (attribute.isPositional()) {
			builder.addPositionalLayer(attribute, (base, pos, interpolator) -> {
				// The sky table already supplies the phase. Don't solve the local solar angle for each sample.
				long ticks = state.forced ? state.forcedTicks : clocks.getInstance(track.vanadium$clock()).totalTicks() + state.offsetAt(pos);
				return state.illuminate(attribute, track.vanadium$modifier().apply(base, track.vanadium$argumentSampler().sample(ticks)), pos);
			});
		} else {
			// No position: the time of the entity or chunk that ticks, which State.darken sets.
			builder.addTimeBasedLayer(attribute, (base, cacheTickId) -> {
				long ticks = state.forced ? state.forcedTicks : clocks.getInstance(track.vanadium$clock()).totalTicks() + state.sampleOffset;
				return state.illuminate(attribute, track.vanadium$modifier().apply(base, track.vanadium$argumentSampler().sample(ticks)), state.samplePosition);
			});
		}
	}

	/** Runs an action with the sky darkening of the level at the local time of a position. */
	public static void at(Level level, double x, double y, double z, Runnable action) {
		at(level, x, y, z, () -> {
			action.run();
			return null;
		});
	}

	/**
	 * Runs an action with the sky darkening of the level at the local time of a position. Vanilla reads one darkening
	 * value for the whole level in many places without a position, such as {@code isBrightOutside} in mob goals, so
	 * the level holds the local value while the entity, chunk or block entity ticks.
	 */
	public static <T> T at(Level level, double x, double y, double z, Supplier<T> action) {
		CubeTimeLevel access = (CubeTimeLevel) level;
		State state = access.vanadium$cubeTime();
		SeamLayout layout = state == null ? null : TerrainPoint.layout(level);
		if (layout == null) {
			return action.get();
		}
		return dev.vanadium.weather.WeatherWorld.at(level, new Vec3(x, y, z), () -> {
			int previous = access.vanadium$skyDarken();
			access.vanadium$setSkyDarken(state.darken(new Vec3(x, y, z)));
			try { return action.get(); }
			finally { access.vanadium$setSkyDarken(previous); }
		});
	}

	/** The sky darkening at the local time of a position, as {@link Level#getSkyDarken} gives it in vanilla. */
	public static int darkenAt(Level level, double x, double y, double z) {
		State state = ((CubeTimeLevel) level).vanadium$cubeTime();
		SeamLayout layout = state == null ? null : TerrainPoint.layout(level);
		return layout == null ? level.getSkyDarken() : state.darken(new Vec3(x, y, z));
	}

	public static final class State {
		private final Level level;
		/** Added to the clock by the layers of attributes that have no position. Zero outside {@link #darken}. */
		private int sampleOffset;
		private Vec3 samplePosition = Vec3.ZERO;
		private final Int2IntOpenHashMap darkenByOffset = new Int2IntOpenHashMap();
		private long darkenTick = Long.MIN_VALUE;
		/** When set, every layer samples this local time, for any position. Set only inside {@link #sampleAt}. */
		private long forcedTicks;
		private boolean forced;

		State(Level level) {
			this.level = level;
		}

		private int offsetAt(Vec3 pos) {
			return CubeTime.offsetAt(this.level, pos);
		}

		@SuppressWarnings("unchecked")
		private <V> V illuminate(EnvironmentAttribute<V> attribute, V value, Vec3 pos) {
			if (forced) return value;
			CelestialSystem system = CelestialWorld.of(level);
			var point = TerrainPoint.at(level, pos);
			// Level construction samples brightness before SolarWorld can freeze
			// registry-only containers such as an omitted initial moon.
			if (system == null || point == null || !system.active(point.layout().body)) return value;
			var layout = point.layout();
			if (!layout.atmosphere) {
				if (attribute == EnvironmentAttributes.SKY_COLOR || attribute == EnvironmentAttributes.FOG_COLOR) return (V) new org.joml.Vector3f();
				if (attribute == EnvironmentAttributes.CLOUD_COLOR || attribute == EnvironmentAttributes.SUNRISE_SUNSET_COLOR) return (V) new org.joml.Vector4f();
				if (attribute == EnvironmentAttributes.STAR_BRIGHTNESS) return (V) Float.valueOf(0.5F);
			}
			boolean skyColor = attribute == EnvironmentAttributes.SKY_COLOR || attribute == EnvironmentAttributes.FOG_COLOR;
			if (!skyColor && attribute != EnvironmentAttributes.SKY_LIGHT_FACTOR && attribute != EnvironmentAttributes.SKY_LIGHT_LEVEL) return value;
			double ticks = CelestialWorld.ticks(level);
			Vec3 local = point.local();
			double eclipse = system.sunlight(CelestialWorld.body(layout), local, ticks);
			if (skyColor) return (V) new org.joml.Vector3f((org.joml.Vector3fc) value).mul((float) (0.1 + 0.9 * eclipse));
			float light = ((Number) value).floatValue();
			if (attribute == EnvironmentAttributes.SKY_LIGHT_LEVEL) return (V) Float.valueOf(light * (float) (0.2 + 0.8 * eclipse));
			// The ambient floor is starlight; extra reflected light needs the illuminated body above the horizon.
			Vec3 normal = surfaceNormal(point);
			double reflected = 0;
			for (var other : system.bodies()) if (!other.equals(layout.body)) {
				Vec3 target = system.relativePosition(layout.body, other, Vec3.ZERO, ticks).subtract(local).normalize();
				double phase = system instanceof dev.vanadium.space.DynamicCelestialSystem dynamic
					? dynamic.illuminatedFraction(layout.body, other, local, ticks) : system.illuminatedFraction(layout.body, local, ticks);
				reflected = Math.max(reflected, phase * Math.max(0, target.dot(normal)));
			}
			double night = 0.12 + 0.88 * reflected;
			return (V) Float.valueOf((float) (light * (0.15 + 0.85 * eclipse) * (0.25 + 0.75 * Math.max(night, Math.min(1, light * 4)))));
		}

		/** Reads attribute values as they are at one local time of day, wherever they are sampled. */
		public <T> T sampleAt(long ticks, Supplier<T> action) {
			EnvironmentAttributeSystem attributes = this.level.environmentAttributes();
			this.forcedTicks = ticks;
			this.forced = true;
			attributes.invalidateTickCache();
			try {
				return action.get();
			} finally {
				this.forced = false;
				attributes.invalidateTickCache();
			}
		}

		private int darken(Vec3 pos) {
			int offset = offsetAt(pos);
			if (this.level.getGameTime() != this.darkenTick) {
				this.darkenTick = this.level.getGameTime();
				this.darkenByOffset.clear();
			}
			int roundedOffset = Math.floorMod(Math.round(offset / (float) DARKEN_STEP) * DARKEN_STEP, DAY_TICKS);
			CelestialSystem system = CelestialWorld.of(level);
			var point = TerrainPoint.at(level, pos);
			int eclipse = system == null || point == null || !system.active(point.layout().body) ? 25
				: (int) Math.round(25 * system.sunlight(point.layout().body, point.local(), CelestialWorld.ticks(level)));
			int weatherKey = Math.round(dev.vanadium.weather.WeatherWorld.rainAt(level, pos) * 7)
				+ 8 * Math.round(dev.vanadium.weather.WeatherWorld.thunderAt(level, pos) * 7);
			int key = roundedOffset + DAY_TICKS * (eclipse + 26 * weatherKey);
			return this.darkenByOffset.computeIfAbsent(key, k -> {
				// The level caches attribute values for the tick, so the cache is cleared around the sample.
				EnvironmentAttributeSystem attributes = this.level.environmentAttributes();
				this.sampleOffset = roundedOffset;
				this.samplePosition = pos;
				attributes.invalidateTickCache();
				float light = dev.vanadium.weather.WeatherWorld.at(level, pos,
					() -> attributes.getDimensionValue(EnvironmentAttributes.SKY_LIGHT_LEVEL));
				this.sampleOffset = 0;
				attributes.invalidateTickCache();
				return (int) (15.0F - light);
			});
		}
	}
}
