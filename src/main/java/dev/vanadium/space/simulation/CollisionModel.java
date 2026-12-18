package dev.vanadium.space.simulation;

import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Reduced impact model: interacting-mass energy, binding/strength threshold and a largest-remnant law.
 * Inspired by Leinhardt & Stewart (2012), not a hydrodynamic solver. Rounded-cube contact and game-unit
 * material strengths are explicit approximations. All unresolved material remains in massive debris bodies.
 */
public final class CollisionModel {
	private CollisionModel() {}

	public static boolean touching(OrbitalBody a, OrbitalBody b) {
		Vec3 delta = b.position.subtract(a.position);
		double bound = a.definition.outerRadius() + b.definition.outerRadius();
		if (delta.lengthSqr() > bound * bound) return false;
		return BodyContact.between(a, b).gap() <= BodyContact.tolerance(a, b);
	}

	public static ImpactEvent collide(OrbitalBody first, OrbitalBody second, long sequence, double ticks, int capacity) {
		return collide(first, second, sequence, ticks, capacity, Set.copyOf(List.of(first.id(), second.id())));
	}

	static ImpactEvent collide(OrbitalBody first, OrbitalBody second, long sequence, double ticks, int capacity, Set<String> reserved) {
		OrbitalBody a = first.mass() >= second.mass() ? first : second, b = a == first ? second : first;
		double total = a.mass() + b.mass();
		Vec3 relative = b.velocity.subtract(a.velocity);
		Vec3 separation = b.position.subtract(a.position);
		double speed2 = relative.lengthSqr();
		double escape2 = 2 * total / Math.max(1e-6, separation.length());
		double reduced = a.mass() * (b.mass() / total);
		double rotational = a.angularMomentum.lengthSqr() / (2 * a.definition.inertia())
			+ b.angularMomentum.lengthSqr() / (2 * b.definition.inertia());
		double q = (0.5 * reduced * speed2 + 0.25 * rotational) / total;
		double r = Math.cbrt(Math.pow(a.radius(), 3) + Math.pow(b.radius(), 3));
		double grazing = speed2 < 1e-20 || separation.lengthSqr() < 1e-20 ? 0
			: separation.cross(relative).length() / Math.sqrt(separation.lengthSqr() * speed2);
		double coupled = Math.max(0.1, 1 - grazing * grazing);
		double threshold = 1.9 * total / r + (a.strength() * a.mass() + b.strength() * b.mass()) / total;
		double severity = q * coupled / threshold;
		boolean stellar = a.definition.kind() == BodyDefinition.Kind.STAR || b.definition.kind() == BodyDefinition.Kind.STAR;
		boolean hitAndRun = !stellar && grazing > a.radius() / (a.radius() + b.radius()) && speed2 > escape2 * 1.05 && capacity >= 2;
		var masses = new ArrayList<Double>();
		ImpactEvent.Outcome outcome;
		if (stellar || capacity < 2 || severity < 0.025) {
			masses.add(total);
			outcome = ImpactEvent.Outcome.MERGER;
		} else if (hitAndRun) {
			double erosion = Math.clamp(severity * 0.18, 0.001, 0.8);
			masses.add(a.mass() * (1 - erosion * 0.25));
			masses.add(b.mass() * (1 - erosion));
			outcome = ImpactEvent.Outcome.HIT_AND_RUN;
		} else {
			double largest = severity < 1.8 ? Math.clamp(1 - 0.5 * severity, 0.1, 1)
				: Math.max(0.015, 0.1 * Math.pow(severity / 1.8, -1.5));
			masses.add(total * largest);
			outcome = largest > a.mass() / total ? ImpactEvent.Outcome.PARTIAL_ACCRETION : ImpactEvent.Outcome.DISRUPTION;
		}
		double remaining = total - masses.stream().mapToDouble(Double::doubleValue).sum();
		int pieces = Math.min(Math.max(0, capacity - masses.size()), remaining > total * 1e-12 ? 6 : 0);
		if (pieces == 0 && remaining > 0) masses.set(0, masses.getFirst() + remaining);
		else for (int i = 0; i < pieces; i++) masses.add(i == pieces - 1
			? total - masses.stream().mapToDouble(Double::doubleValue).sum() : remaining / pieces);
		Vec3 center = a.position.add(separation.scale(b.mass() / total));
		Vec3 velocity = a.velocity.add(relative.scale(b.mass() / total));
		Vec3 momentum = a.angularMomentum.add(b.angularMomentum)
			.add(a.position.subtract(center).cross(a.velocity.subtract(velocity).scale(a.mass())))
			.add(b.position.subtract(center).cross(b.velocity.subtract(velocity).scale(b.mass())));
		double relativeEnergy = 0.5 * reduced * speed2;
		var material = stellar ? BodyDefinition.Material.STELLAR : a.definition.material();
		double shapeA = a.definition.rounding() / a.radius(), shapeB = b.definition.rounding() / b.radius();
		// Accreting a rocky planet must not turn a spherical star into a cube. Blend the stellar
		// remnant's shape by contributed volume, using the same volume law as its radius.
		double rounding = stellar ? shapeA + (shapeB - shapeA) * Math.pow(b.radius() / r, 3) : Math.min(shapeA, shapeB);
		double retained = hitAndRun ? 0.8 : Math.clamp(0.05 + 0.15 * severity, 0.05, 0.35);
		var outputs = fragments(List.of(a, b), masses, center, velocity, momentum, r, rounding,
			relativeEnergy * retained, material, sequence, stellar, reserved);
		double before = internalEnergy(List.of(a, b), center, velocity);
		double after = internalEnergy(outputs, center, velocity);
		double heat = a.heat + b.heat + before - after;
		if (heat < -Math.max(1e-9, Math.abs(before) * 1e-12) && outputs.size() > 1) {
			// Fragmentation must pay its binding/fracture energy. An under-funded breakup reaccumulates.
			outputs = fragments(List.of(a, b), List.of(total), center, velocity, momentum, r, rounding, 0, material, sequence, stellar, reserved);
			heat = a.heat + b.heat + before - internalEnergy(outputs, center, velocity);
			outcome = ImpactEvent.Outcome.MERGER;
		}
		if (heat < -Math.max(1e-9, Math.abs(before) * 1e-12)) {
			// A rapidly rotating system cannot collapse to one body: retain a binary carrying orbital angular momentum.
			outputs = fragments(List.of(a, b), List.of(a.mass(), b.mass()), center, velocity, momentum, r, rounding, 0, material, sequence, stellar, reserved);
			heat = a.heat + b.heat + before - internalEnergy(outputs, center, velocity);
			outcome = ImpactEvent.Outcome.HIT_AND_RUN;
		}
		if (heat < -Math.max(1e-9, Math.abs(before) * 1e-12)) return bounce(a, b, sequence, ticks);
		heat = Math.max(0, heat);
		for (var output : outputs) output.heat = heat * output.mass() / total;
		return new ImpactEvent(sequence, ticks, outcome, List.of(a, b), outputs, heat - a.heat - b.heat);
	}

	public static ImpactEvent disrupt(OrbitalBody body, long sequence, double ticks, int capacity) {
		return disrupt(body, sequence, ticks, capacity, Set.of(body.id()));
	}

	static ImpactEvent disrupt(OrbitalBody body, long sequence, double ticks, int capacity, Set<String> reserved) {
		int count = Math.min(4, capacity);
		var masses = new ArrayList<Double>();
		for (int i = 0; i < count; i++) masses.add(body.mass() / count);
		var outputs = fragments(List.of(body), masses, body.position, body.velocity, body.angularMomentum,
			body.radius(), body.definition.rounding() / body.radius(), 0, body.definition.material(), sequence, false, reserved);
		for (var output : outputs) output.heat = body.heat / count;
		return new ImpactEvent(sequence, ticks, ImpactEvent.Outcome.TIDAL_DISRUPTION, List.of(body), outputs, 0);
	}

	/** An under-funded breakup can dissipate contact energy without inventing new binding or spin energy. */
	public static ImpactEvent bounce(OrbitalBody a, OrbitalBody b, long sequence, double ticks) {
		var x = a.copy(); var y = b.copy();
		var contact = BodyContact.between(a, b);
		Vec3 normal = contact.normal();
		Vec3 armA = contact.armA().add(b.position.subtract(a.position)).add(contact.armB()).scale(0.5);
		Vec3 armB = armA.subtract(b.position.subtract(a.position));
		double closing = b.velocity.subtract(a.velocity).add(b.spin().cross(armB)).subtract(a.spin().cross(armA)).dot(normal);
		double inverseMass = 1 / a.mass() + 1 / b.mass()
			+ armA.cross(normal).lengthSqr() / a.definition.inertia() + armB.cross(normal).lengthSqr() / b.definition.inertia();
		double impulse = Math.max(0, -1.5 * closing / inverseMass);
		x.velocity = x.velocity.subtract(normal.scale(impulse / a.mass()));
		y.velocity = y.velocity.add(normal.scale(impulse / b.mass()));
		x.angularMomentum = x.angularMomentum.subtract(armA.cross(normal).scale(impulse));
		y.angularMomentum = y.angularMomentum.add(armB.cross(normal).scale(impulse));
		double heat = closing < 0 ? 0.5 / inverseMass * closing * closing * 0.75 : 0;
		x.heat += heat * a.mass() / (a.mass() + b.mass());
		y.heat += heat * b.mass() / (a.mass() + b.mass());
		return new ImpactEvent(sequence, ticks, ImpactEvent.Outcome.HIT_AND_RUN, List.of(a, b), List.of(x, y), heat);
	}

	/** Pay for remnant self-binding, kinetic/spin energy and the change in the other bodies' potential. */
	public static ImpactEvent account(ImpactEvent event, List<OrbitalBody> environment) {
		var ids = event.sources().stream().map(OrbitalBody::id).toList();
		double sourceMass = event.sources().stream().mapToDouble(OrbitalBody::mass).sum();
		Vec3 reference = event.sources().getFirst().velocity, relative = Vec3.ZERO;
		for (var source : event.sources()) relative = relative.add(source.velocity.subtract(reference).scale(source.mass() / sourceMass));
		Vec3 velocity = reference.add(relative);
		// Common translation cancels analytically, before squaring velocities.
		double before = internalEnergy(event.sources(), Vec3.ZERO, velocity);
		double after = internalEnergy(event.remnants(), Vec3.ZERO, velocity);
		for (var other : environment) if (!ids.contains(other.id())) {
			for (var source : event.sources()) before += potential(source, other);
			for (var remnant : event.remnants()) after += potential(remnant, other);
		}
		double previousHeat = event.sources().stream().mapToDouble(b -> b.heat).sum();
		double heat = previousHeat + before - after;
		if (heat < -Math.max(1e-10, Math.abs(before) * 1e-12)) return null;
		double total = event.remnants().stream().mapToDouble(OrbitalBody::mass).sum();
		var remnants = event.remnants().stream().map(OrbitalBody::copy).toList();
		for (var remnant : remnants) remnant.heat = Math.max(0, heat) * remnant.mass() / total;
		return new ImpactEvent(event.sequence(), event.ticks(), event.outcome(), event.sources(), remnants, heat - previousHeat);
	}

	/** Each sequence/ordinal has its own suffix space. Initial IDs own their terrain even after retirement. */
	static String remnantId(long sequence, int ordinal, Set<String> reserved) {
		String base = "impact_" + sequence + "_" + ordinal;
		String id = base;
		for (int suffix = 1; reserved.contains(id); suffix++) id = base + "_" + suffix;
		return id;
	}

	private static List<OrbitalBody> fragments(List<OrbitalBody> sources, List<Double> masses, Vec3 center, Vec3 velocity,
			Vec3 angularMomentum, double volumeRadius, double roundingFraction, double kinetic,
			BodyDefinition.Material material, long sequence, boolean stellar, Set<String> reserved) {
		double total = masses.stream().mapToDouble(Double::doubleValue).sum();
		var output = new ArrayList<OrbitalBody>();
		for (int i = 0; i < masses.size(); i++) {
			double radius = volumeRadius * Math.cbrt(masses.get(i) / total);
			double z = 1 - 2 * (i + 0.5) / masses.size(), angle = i * 2.399963229728653 + sequence * 0.718;
			Vec3 direction = new Vec3(Math.sqrt(1 - z * z) * Math.cos(angle), z, Math.sqrt(1 - z * z) * Math.sin(angle));
			Vec3 position = masses.size() == 1 ? center : center.add(direction.scale(volumeRadius * 3));
			Vec3 v = masses.size() == 1 ? velocity : velocity.add(direction);
			var primary = sources.getFirst();
			var kind = stellar ? i == 0 ? BodyDefinition.Kind.STAR : BodyDefinition.Kind.DEBRIS
				: radius < 3 ? BodyDefinition.Kind.DEBRIS : BodyDefinition.Kind.FRAGMENT;
			if (!stellar && i == 0 && masses.getFirst() >= primary.mass() * 0.5
				&& primary.definition.kind() == BodyDefinition.Kind.PLANET) kind = BodyDefinition.Kind.PLANET;
			var definition = new BodyDefinition(remnantId(sequence, i, reserved),
				(i == 0 ? primary.definition.name().substring(0, Math.min(64, primary.definition.name().length())) + " remnant" : "Fragment " + sequence + "." + i), kind, primary.definition.parent(),
				radius, Math.min(radius, radius * roundingFraction), masses.get(i),
				primary.definition.seed() ^ (sequence * 0x9e3779b97f4a7c15L + i), material, position, v, Vec3.ZERO,
				masses.size() == 1 ? primary.orientation : new Quaterniond().rotationAxis(angle, direction.x, direction.y, direction.z));
			var fragment = new OrbitalBody(definition);
			fragment.composition.clear();
			for (var source : sources) source.composition.forEach((component, mass) ->
				fragment.composition.merge(component, mass * fragment.mass() / total, Double::sum));
			output.add(fragment);
		}
		Vec3 centerError = Vec3.ZERO, velocityError = Vec3.ZERO;
		for (var b : output) {
			centerError = centerError.add(b.position.subtract(center).scale(b.mass() / total));
			velocityError = velocityError.add(b.velocity.subtract(velocity).scale(b.mass() / total));
		}
		double unitEnergy = 0;
		for (var b : output) {
			b.position = b.position.subtract(centerError);
			b.velocity = b.velocity.subtract(velocityError);
			unitEnergy += 0.5 * b.mass() * b.velocity.subtract(velocity).lengthSqr();
		}
		double scale = unitEnergy > 0 ? Math.sqrt(Math.max(0, kinetic) / unitEnergy) : 0;
		// Minimum-energy distribution of the inherited angular momentum across orbit and spin.
		var inertia = new org.joml.Matrix3d().zero();
		for (var b : output) {
			Vec3 p = b.position.subtract(center);
			double own = b.definition.inertia(), mass = b.mass();
			inertia.add(new org.joml.Matrix3d(
				own + mass * (p.y * p.y + p.z * p.z), -mass * p.x * p.y, -mass * p.x * p.z,
				-mass * p.x * p.y, own + mass * (p.x * p.x + p.z * p.z), -mass * p.y * p.z,
				-mass * p.x * p.z, -mass * p.y * p.z, own + mass * (p.x * p.x + p.y * p.y)));
		}
		var w = inertia.invert().transform(new org.joml.Vector3d(angularMomentum.x, angularMomentum.y, angularMomentum.z));
		Vec3 spin = new Vec3(w.x, w.y, w.z);
		for (var b : output) {
			b.velocity = velocity.add(b.velocity.subtract(velocity).scale(scale)).add(spin.cross(b.position.subtract(center)));
			b.angularMomentum = spin.scale(b.definition.inertia());
		}
		return output;
	}

	public static double bindingEnergy(OrbitalBody body) {
		double factor = 0.4706 + 0.1294 * body.definition.rounding() / body.radius();
		return -factor * body.mass() * body.mass() / body.radius();
	}

	/**
	 * Finite-size contact floor for interpenetrating initial conditions. Outside
	 * the sum of the inscribed radii this is the usual point-mass potential.
	 * Its flat interior has zero pair force; it cannot fund a singular bounce loop.
	 */
	static double potential(OrbitalBody a, OrbitalBody b) {
		return -a.mass() * b.mass() / Math.max(a.radius() + b.radius(), a.position.distanceTo(b.position));
	}

	private static double internalEnergy(List<OrbitalBody> bodies, Vec3 center, Vec3 velocity) {
		double energy = 0;
		for (int i = 0; i < bodies.size(); i++) {
			var b = bodies.get(i);
			energy += bindingEnergy(b) + 0.5 * b.mass() * b.velocity.subtract(velocity).lengthSqr()
				+ b.angularMomentum.lengthSqr() / (2 * b.definition.inertia());
			for (int j = i + 1; j < bodies.size(); j++)
				energy += potential(b, bodies.get(j));
		}
		return energy;
	}
}
