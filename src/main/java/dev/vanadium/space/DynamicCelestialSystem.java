package dev.vanadium.space;

import dev.vanadium.cube.CubePlanetMath;
import dev.vanadium.space.simulation.BodyDefinition;
import dev.vanadium.space.simulation.OrbitalBody;
import dev.vanadium.space.simulation.SolarSimulation;
import dev.vanadium.space.simulation.SystemDefinition;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;

import java.util.ArrayList;
import java.util.List;

/** Body-frame adapter: existing terrain/flight code consumes the same interface as the legacy ephemeris. */
public final class DynamicCelestialSystem extends CelestialSystem {
	private final SolarSimulation simulation;

	public DynamicCelestialSystem(SystemDefinition definition) { this(new SolarSimulation(definition)); }

	public DynamicCelestialSystem(SolarSimulation simulation) {
		super((int) simulation.initial().body("home").radius(), (int) simulation.initial().body("home").rounding(),
			simulation.initial().body("home").seed());
		this.simulation = simulation;
	}

	public SolarSimulation simulation() { return simulation; }

	/** A transfer needs 25% more attraction than the current body. Among eligible destinations the strongest wins. */
	Body transferDestination(Body current, Vec3 local, double ticks) {
		Vec3 space = toSpace(current, local, ticks);
		double threshold = mass(current) / Math.max(1, local.lengthSqr()) * 1.25;
		double strongest = threshold;
		OrbitalBody destination = null;
		for (var candidate : simulation.bodies()) {
			if (!candidate.definition.landable() || candidate.id().equals(current.id())) continue;
			double gravity = candidate.mass() / Math.max(1, candidate.position.distanceToSqr(space));
			if (gravity > strongest) {
				strongest = gravity;
				destination = candidate;
			}
		}
		return destination == null ? current : Body.of(destination.id());
	}

	public OrbitalBody state(Body body) {
		var state = simulation.body(body.id());
		if (state != null) return state;
		// Retired terrain remains addressable for collision receipts and saved portal/player migration.
		var source = simulation.latestSource(body.id());
		if (source != null) return source;
		for (var initial : simulation.initial().bodies()) if (initial.id().equals(body.id())) return new OrbitalBody(initial);
		throw new IllegalArgumentException("Unknown celestial body " + body.id());
	}

	private double fraction(double ticks) { return Math.clamp(ticks - simulation.ticks(), 0, 1); }
	@Override public Vec3 position(Body body, double ticks) {
		var b = state(body);
		return b.position.add(b.velocity.scale(fraction(ticks)));
	}
	@Override public Vec3 velocity(Body body, double ticks) { return state(body).velocity; }
	@Override public Vec3 acceleration(Body body, double ticks) {
		Vec3 p = position(body, ticks), result = Vec3.ZERO;
		for (var other : simulation.bodies()) if (!other.id().equals(body.id()))
			result = result.add(attraction(other.position.subtract(p), other.mass()));
		return result;
	}
	@Override public Quaterniond rotation(Body body, double ticks) {
		var b = state(body);
		Vec3 omega = b.spin();
		double speed = omega.length();
		var q = new Quaterniond(b.orientation);
		if (speed > 0) q.premul(new Quaterniond().rotationAxis(speed * fraction(ticks),
			omega.x / speed, omega.y / speed, omega.z / speed));
		return q;
	}
	@Override public Vec3 angularVelocity(Body body) { return state(body).spin(); }
	@Override public Vec3 spinVelocity(Body body, Vec3 local) { return state(body).localSpin().cross(local); }
	@Override public Vec3 axis(Body body, double ticks) {
		Vec3 axis = unit(state(body).localSpin());
		// CubeTime's hour-angle convention follows the original negative spin.
		return axis.equals(Vec3.ZERO) ? AXIS : axis.reverse();
	}
	@Override public int radius(Body body) { return Math.max(3, (int) Math.round(state(body).radius())); }
	@Override public int rounding(Body body) { return Math.clamp((int) Math.round(state(body).definition.rounding()), 0, radius(body)); }
	@Override public long seed(Body body) { return state(body).definition.seed(); }
	@Override public double mass(Body body) { return state(body).mass(); }
	@Override public boolean atmosphere(Body body) { return state(body).definition.atmosphere(); }
	@Override public double sunSize() { return simulation.star().radius(); }
	@Override public boolean active(Body body) { return simulation.body(body.id()) != null; }
	@Override public List<Body> bodies() {
		return simulation.bodies().stream().filter(b -> b.definition.kind() != BodyDefinition.Kind.STAR)
			.map(b -> Body.of(b.id())).toList();
	}
	@Override public Vec3 sunDirection(Body body, Vec3 local, double ticks) {
		return rotate(rotation(body, ticks).conjugate(), simulation.star().position.subtract(toSpace(body, local, ticks))).normalize();
	}
	@Override public Vec3 sunOrigin(Body body, Vec3 local, double ticks) {
		return rotate(SolarShape.fromSpace(), toSpace(body, local, ticks).subtract(simulation.star().position)).scale(1 / sunSize());
	}
	@Override public Vec3 tides(Body body, Vec3 local, double ticks) {
		Vec3 p = toSpace(body, local, ticks), result = Vec3.ZERO;
		for (var other : simulation.bodies()) if (!other.id().equals(body.id()))
			result = result.add(attraction(other.position.subtract(p), other.mass()));
		return rotate(rotation(body, ticks).conjugate(), result.subtract(acceleration(body, ticks)));
	}
	@Override public Vec3 frameAcceleration(Body body, Vec3 local, Vec3 velocity, double ticks, double rate) {
		var b = state(body);
		Vec3 omega = b.localSpin().scale(rate);
		Vec3 translation = rotate(rotation(body, ticks).conjugate(), acceleration(body, ticks)).scale(1 - rate * rate);
		Vec3 alpha = rotate(rotation(body, ticks).conjugate(), tidalAngularAcceleration(b)).scale(rate * rate);
		return tides(body, local, ticks).add(translation).subtract(omega.cross(velocity).scale(2))
			.subtract(omega.cross(omega.cross(local))).subtract(alpha.cross(local));
	}

	private Vec3 tidalAngularAcceleration(OrbitalBody b) {
		Vec3 torque = Vec3.ZERO;
		for (var other : simulation.bodies()) {
			if (other == b) continue;
			Vec3 delta = other.position.subtract(b.position);
			double distance = delta.length();
			if (distance <= b.definition.outerRadius() + other.definition.outerRadius()) continue;
			Vec3 radial = delta.scale(1 / distance);
			Vec3 orbital = delta.cross(other.velocity.subtract(b.velocity)).scale(1 / (distance * distance));
			Vec3 difference = b.spin().subtract(orbital);
			difference = difference.subtract(radial.scale(difference.dot(radial)));
			double coefficient = 0.003 * other.mass() * other.mass() * Math.pow(b.radius() / distance, 5) / distance;
			torque = torque.subtract(difference.scale(coefficient));
		}
		return torque.scale(1 / b.definition.inertia());
	}

	public double illuminatedFraction(Body observer, Body target, Vec3 local, double ticks) {
		Vec3 center = position(target, ticks), eye = toSpace(observer, local, ticks);
		return (1 + simulation.star().position.subtract(center).normalize().dot(eye.subtract(center).normalize())) * 0.5
			* sunlight(target, Vec3.ZERO, ticks);
	}
	@Override public double illuminatedFraction(Body observer, Vec3 local, double ticks) {
		double light = 0;
		for (var target : bodies()) if (!target.equals(observer))
			light = Math.max(light, illuminatedFraction(observer, target, local, ticks));
		return light;
	}

	@Override public double sunlight(Body body, Vec3 local, double ticks) {
		Vec3 eye = toSpace(body, local, ticks), sun = simulation.star().position.subtract(eye);
		double sunDistance = sun.length();
		double angle = Math.asin(Math.min(1, sunSize() / sunDistance));
		var occluders = new ArrayList<OrbitalBody>();
		for (var candidate : simulation.bodies()) {
			if (candidate.id().equals(body.id()) || candidate.definition.kind() == BodyDefinition.Kind.STAR) continue;
			Vec3 delta = candidate.position.subtract(eye);
			if (delta.dot(sun) <= 0 || delta.lengthSqr() >= sun.lengthSqr()) continue;
			double separation = Math.atan2(sun.cross(delta).length(), sun.dot(delta));
			if (separation <= angle + Math.asin(Math.min(1, candidate.definition.outerRadius() / delta.length())))
				occluders.add(candidate);
		}
		if (occluders.isEmpty()) return 1;
		Vec3 direction = sun.normalize();
		Vec3 side = direction.cross(Math.abs(direction.y) < 0.9 ? new Vec3(0, 1, 0) : new Vec3(1, 0, 0)).normalize();
		Vec3 up = side.cross(direction).normalize();
		int visible = 0;
		for (int i = 0; i < 128; i++) {
			double r = Math.sqrt((i + 0.5) / 128) * Math.tan(angle), a = i * 2.399963229728653;
			Vec3 ray = direction.add(side.scale(r * Math.cos(a))).add(up.scale(r * Math.sin(a))).normalize();
			boolean hidden = false;
			for (var other : occluders) if (intersects(other, eye, ray, sunDistance)) { hidden = true; break; }
			if (!hidden) visible++;
		}
		return visible / 128.0;
	}

	private static boolean intersects(OrbitalBody b, Vec3 origin, Vec3 ray, double maximum) {
		Vec3 p = b.local(origin), direction = rotate(new Quaterniond(b.orientation).conjugate(), ray);
		double closest = -p.dot(direction), radius = b.definition.outerRadius();
		double discriminant = radius * radius - (p.lengthSqr() - closest * closest);
		if (discriminant < 0) return false;
		double half = Math.sqrt(discriminant), t = Math.max(0, closest - half), end = Math.min(maximum, closest + half);
		for (int i = 0; i < 64 && t <= end; i++) {
			Vec3 point = p.add(direction.scale(t));
			double gap = CubePlanetMath.roundedCubeDistance(point.x, point.y, point.z, b.radius(), b.definition.rounding());
			if (gap < 0.02) return true;
			t += Math.max(0.02, gap);
		}
		return false;
	}
	private static Vec3 attraction(Vec3 delta, double mass) {
		double d = Math.max(1e-6, delta.length());
		return delta.scale(mass / (d * d * d));
	}
}
