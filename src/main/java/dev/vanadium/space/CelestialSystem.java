package dev.vanadium.space;

import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3d;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/** Analytic, double-precision ephemerides. Coordinates are heliocentric; terrain coordinates stay body-local. */
public class CelestialSystem {
	public static final double DAY = 24000.0;
	/** New worlds turn more slowly without rescaling the shared clock or either orbit. */
	public static final int DEFAULT_ROTATION_PERIOD_SCALE = 2;
	public static final double YEAR_DAYS = 96.0;
	public static final double PHASE_DAYS = 8.0;
	public static final double MOON_RATIO = 3474.8 / 12742.0;
	public static final double MOON_GRAVITY = 1.0 / 6.0;
	// Vanilla's bright 8/32-wide solar body on a 60-wide quad, at distance 100; excludes its texture halo.
	public static final double SUN_ANGULAR_RADIUS = Math.atan(0.075);
	public static final Vec3 AXIS = new Vec3(1, 1, 1).normalize();
	public static final Vec3 MOON_AXIS = new Vec3(1, 0, 1).normalize();
	public static final Vec3 U = new Vec3(-1, 2, -1).normalize();
	public static final Vec3 V = new Vec3(-1, 0, 1).normalize();
	/** Stable identifiers; the two original identifiers retain their legacy aliases. */
	public record Body(String id) {
		public static final Body PLANET = new Body("home"), MOON = new Body("moon");
		public static Body of(String id) { return id.equals("home") ? PLANET : id.equals("moon") ? MOON : new Body(id); }
		public static Body[] values() { return new Body[] {PLANET, MOON}; }
		public int ordinal() { return equals(PLANET) ? 0 : 1; }
	}

	/** Orbital and spin velocities can be much smaller than Minecraft's movement-vector cutoff. */
	public static Vec3 unit(Vec3 vector) {
		double length = Math.hypot(Math.hypot(vector.x, vector.y), vector.z);
		return length == 0 ? Vec3.ZERO : new Vec3(vector.x / length, vector.y / length, vector.z / length);
	}

	public final int planetRadius, moonRadius, planetRounding, moonRounding;
	public final long seed;
	public final double yearDays, phaseDays, year, lunarPeriod, spinPeriod, planetMu, moonMu, sunMu, solarRadius, lunarRadius, sunRadius;
	public final int rotationPeriodScale;
	private final double moonSpinPeriod;
	private final Quaterniond lunarPlane;

	public CelestialSystem(int radius, int rounding, long seed) {
		this(radius, rounding, seed, YEAR_DAYS, PHASE_DAYS);
	}

	public CelestialSystem(int radius, int rounding, long seed, double yearDays, double phaseDays) {
		this(radius, rounding, seed, yearDays, phaseDays, LunarOrbit.fit(radius, rounding));
	}

	public CelestialSystem(int radius, int rounding, long seed, double yearDays, double phaseDays, LunarOrbit moon) {
		this(radius, rounding, seed, yearDays, phaseDays, moon, 1);
	}

	public CelestialSystem(int radius, int rounding, long seed, double yearDays, double phaseDays, LunarOrbit moon, int rotationPeriodScale) {
		if (radius < 15 || rounding < 2 || rounding >= radius || !Double.isFinite(yearDays)
			|| yearDays < 32 || !Double.isFinite(phaseDays) || phaseDays < 2 || phaseDays > yearDays / 4
			|| rotationPeriodScale < 1 || rotationPeriodScale > 2) {
			throw new IllegalArgumentException("Invalid celestial dimensions or periods");
		}
		this.planetRadius = radius;
		this.moonRadius = moon.radius();
		this.planetRounding = rounding;
		this.moonRounding = moon.rounding();
		if (moon.distance() < LunarOrbit.minimumDistance(radius, rounding, moonRadius) - 1e-6)
			throw new IllegalArgumentException("Lunar orbit overlaps planetary air or travel transitions");
		this.seed = seed;
		this.yearDays = yearDays;
		this.phaseDays = phaseDays;
		this.year = DAY * yearDays;
		this.lunarPeriod = DAY / (1.0 / phaseDays + 1.0 / yearDays);
		this.rotationPeriodScale = rotationPeriodScale;
		this.spinPeriod = rotationPeriodScale * DAY / (1.0 + 1.0 / yearDays);
		this.moonSpinPeriod = rotationPeriodScale * lunarPeriod;
		this.planetMu = 0.08 * radius * (double) radius;
		this.moonMu = 0.08 * MOON_GRAVITY * moonRadius * (double) moonRadius;
		this.sunMu = planetMu * 332946.0;
		this.solarRadius = orbitRadius(sunMu, year);
		this.lunarRadius = moon.distance();
		this.sunRadius = SolarShape.halfWidth(solarRadius);
		this.lunarPlane = new Quaterniond().rotationAxis(Math.toRadians(5), U.x, U.y, U.z);
	}

	public LunarOrbit moonOrbit() { return new LunarOrbit(moonRadius, moonRounding, lunarRadius); }

	public double moonTransferRadius() { return LunarOrbit.transferRadius(moonRadius); }

	public static double orbitRadius(double mu, double period) {
		return Math.cbrt(mu * Math.pow(period / (2 * Math.PI), 2));
	}

	private static double phase(double ticks, double period) {
		return (ticks % period) / period * (2 * Math.PI);
	}

	private Vec3 circle(double ticks, double period, double radius) {
		double a = -phase(ticks, period);
		return U.scale(-radius * Math.cos(a)).add(V.scale(-radius * Math.sin(a)));
	}

	public Vec3 position(Body body, double ticks) {
		Vec3 planet = circle(ticks, year, solarRadius);
		return body == Body.PLANET ? planet : planet.add(rotate(lunarPlane, circle(ticks, lunarPeriod, lunarRadius)));
	}

	public Vec3 velocity(Body body, double ticks) {
		Vec3 p = circle(ticks, year, solarRadius);
		Vec3 planet = AXIS.cross(p).scale(-2 * Math.PI / year);
		return body == Body.PLANET ? planet : planet.add(
			rotate(lunarPlane, AXIS.cross(circle(ticks, lunarPeriod, lunarRadius))).scale(-2 * Math.PI / lunarPeriod));
	}

	/** Second derivative of the prescribed body orbit, used by the translating reference frame. */
	public Vec3 acceleration(Body body, double ticks) {
		Vec3 planet = circle(ticks, year, solarRadius).scale(-Math.pow(2 * Math.PI / year, 2));
		return body == Body.PLANET ? planet : planet.add(
			rotate(lunarPlane, circle(ticks, lunarPeriod, lunarRadius)).scale(-Math.pow(2 * Math.PI / lunarPeriod, 2)));
	}

	/** The diagonal axis avoids putting an entire cube face at a rotational pole. */
	public Quaterniond rotation(Body body, double ticks) {
		if (body == Body.PLANET) {
			return new Quaterniond().rotationAxis(Math.PI / 2 - phase(ticks, spinPeriod), AXIS.x, AXIS.y, AXIS.z);
		}
		// The near face points at the planet at tick zero. Only the original 1× spin stays locked.
		Vec3 up = rotate(lunarPlane, circle(ticks, moonSpinPeriod, 1)).reverse();
		Vec3 north = rotate(lunarPlane, AXIS);
		Vec3 side = up.cross(north).normalize();
		return new Quaterniond().setFromNormalized(new Matrix3d(
			side.x, side.y, side.z, up.x, up.y, up.z, north.x, north.y, north.z)).rotateY(-Math.PI / 4);
	}

	private double spinSpeed(Body body) {
		return -2 * Math.PI / (body == Body.PLANET ? spinPeriod : moonSpinPeriod);
	}

	public Vec3 angularVelocity(Body body) {
		return (body == Body.PLANET ? AXIS : rotate(lunarPlane, AXIS)).scale(spinSpeed(body));
	}

	public Vec3 toSpace(Body body, Vec3 local, double ticks) {
		return position(body, ticks).add(rotate(rotation(body, ticks), local));
	}

	public Vec3 toLocal(Body body, Vec3 space, double ticks) {
		return rotate(rotation(body, ticks).conjugate(), space.subtract(position(body, ticks)));
	}

	public Vec3 sunDirection(Body body, Vec3 local, double ticks) {
		return rotate(rotation(body, ticks).conjugate(), toSpace(body, local, ticks).reverse()).normalize();
	}

	public double sunAngularRadius(Body body, Vec3 local, double ticks) {
		return SolarShape.angularRadius(sunOrigin(body, local, ticks));
	}

	public Vec3 sunOrigin(Body body, Vec3 local, double ticks) {
		return rotate(SolarShape.fromSpace(), toSpace(body, local, ticks)).scale(1 / sunRadius);
	}

	public Vec3 relativePosition(Body observer, Body target, Vec3 local, double ticks) {
		return toLocal(observer, toSpace(target, local, ticks), ticks);
	}

	public Vec3 transferVelocity(Body from, Body to, Vec3 local, Vec3 velocity, double ticks, double rate) {
		Vec3 global = rotate(rotation(from, ticks), velocity.add(spinVelocity(from, local).scale(rate)))
			.add(velocity(from, ticks).scale(rate));
		Vec3 targetLocal = relativePosition(to, from, local, ticks);
		return rotate(rotation(to, ticks).conjugate(), global.subtract(velocity(to, ticks).scale(rate)))
			.subtract(spinVelocity(to, targetLocal).scale(rate));
	}

	public Vec3 spinVelocity(Body body, Vec3 local) {
		return axis(body, 0).cross(local).scale(spinSpeed(body));
	}

	/** Acceleration in rotating body coordinates, with the clock rate applied to both rotation terms. */
	public Vec3 frameAcceleration(Body body, Vec3 local, Vec3 velocity, double ticks, double rate) {
		Vec3 omega = axis(body, ticks).scale(spinSpeed(body) * rate);
		Vec3 translation = rotate(rotation(body, ticks).conjugate(), acceleration(body, ticks)).scale(1 - rate * rate);
		return tides(body, local, ticks).add(translation).subtract(omega.cross(velocity).scale(2))
			.subtract(omega.cross(omega.cross(local)));
	}

	/** External attraction minus the actual acceleration of the translating reference frame. */
	public Vec3 tides(Body body, Vec3 local, double ticks) {
		Vec3 point = toSpace(body, local, ticks);
		Body other = body == Body.PLANET ? Body.MOON : Body.PLANET;
		double mu = other == Body.PLANET ? planetMu : moonMu;
		Vec3 pull = attraction(point.reverse(), sunMu).add(attraction(position(other, ticks).subtract(point), mu))
			.subtract(acceleration(body, ticks));
		return rotate(rotation(body, ticks).conjugate(), pull);
	}

	private static Vec3 attraction(Vec3 delta, double mu) {
		double d = Math.max(delta.length(), 1);
		return delta.scale(mu / (d * d * d));
	}

	public int radius(Body body) {
		return body == Body.PLANET ? planetRadius : moonRadius;
	}

	public java.util.List<Body> bodies() { return java.util.List.of(Body.PLANET, Body.MOON); }
	public int rounding(Body body) { return body == Body.PLANET ? planetRounding : moonRounding; }
	public long seed(Body body) { return seed; }
	public double mass(Body body) { return body == Body.PLANET ? planetMu : moonMu; }
	public boolean atmosphere(Body body) { return body == Body.PLANET; }
	public Vec3 axis(Body body, double ticks) { return body == Body.PLANET ? AXIS : MOON_AXIS; }
	public double sunSize() { return sunRadius; }
	public boolean active(Body body) { return bodies().contains(body); }

	public double illuminatedFraction(Body observerBody, Vec3 local, double ticks) {
		Body target = observerBody == Body.PLANET ? Body.MOON : Body.PLANET;
		Vec3 center = position(target, ticks);
		Vec3 observer = toSpace(observerBody, local, ticks);
		return (1 + center.reverse().normalize().dot(observer.subtract(center).normalize())) * 0.5
			* sunlight(target, Vec3.ZERO, ticks);
	}

	/** Fraction of the cubic solar surface visible past the other rounded body, for finite-area eclipse dimming. */
	public double sunlight(Body body, Vec3 local, double ticks) {
		Vec3 observer = toSpace(body, local, ticks);
		Body other = body == Body.PLANET ? Body.MOON : Body.PLANET;
		Vec3 sun = observer.reverse();
		Vec3 occluder = position(other, ticks).subtract(observer);
		if (occluder.dot(sun) <= 0 || occluder.lengthSqr() >= sun.lengthSqr()) return 1;
		double solarAngle = sunAngularRadius(body, local, ticks);
		double bodyAngle = Math.asin(Math.min(1, radius(other) * Math.sqrt(3) / occluder.length()));
		double separation = Math.atan2(sun.cross(occluder).length(), sun.dot(occluder));
		if (separation > bodyAngle + solarAngle) return 1;
		Quaterniond inverse = rotation(other, ticks).conjugate();
		Vec3 origin = rotate(inverse, observer.subtract(position(other, ticks)));
		Vec3 direction = rotate(inverse, sun.normalize());
		Vec3 side = direction.cross(Math.abs(direction.y) < 0.9 ? new Vec3(0, 1, 0) : new Vec3(1, 0, 0)).normalize();
		Vec3 up = side.cross(direction).normalize();
		Vec3 solarOrigin = sunOrigin(body, local, ticks);
		Quaterniond solarFromOther = SolarShape.fromSpace().mul(rotation(other, ticks));
		int visible = 0, emitted = 0;
		// Uniform angular-area samples, clipped to the actual cubic emitter before testing the occluder.
		for (int i = 0; i < 256; i++) {
			double r = Math.sqrt((i + 0.5) / 256.0) * Math.tan(solarAngle);
			double a = i * 2.399963229728653;
			Vec3 ray = direction.add(side.scale(r * Math.cos(a))).add(up.scale(r * Math.sin(a))).normalize();
			if (!SolarShape.intersects(solarOrigin, rotate(solarFromOther, ray))) continue;
			emitted++;
			if (!intersects(other, origin, ray)) visible++;
		}
		return emitted == 0 ? 1 : visible / (double) emitted;
	}

	private boolean intersects(Body body, Vec3 origin, Vec3 ray) {
		double radius = radius(body);
		double closest = -origin.dot(ray);
		double discriminant = radius * radius * 3 - (origin.lengthSqr() - closest * closest);
		if (discriminant < 0) return false;
		double half = Math.sqrt(discriminant);
		double t = Math.max(0, closest - half), end = closest + half;
		int rounding = body == Body.PLANET ? planetRounding : moonRounding;
		for (int i = 0; i < 48 && t <= end; i++) {
			Vec3 p = origin.add(ray.scale(t));
			double gap = dev.vanadium.cube.CubePlanetMath.roundedCubeDistance(p.x, p.y, p.z, radius, rounding);
			if (gap < 0.01) return true;
			t += Math.max(0.01, gap);
		}
		return false;
	}

	public static Vec3 rotate(Quaterniond q, Vec3 v) {
		Vector3d r = q.transform(new Vector3d(v.x, v.y, v.z));
		return new Vec3(r.x, r.y, r.z);
	}
}
