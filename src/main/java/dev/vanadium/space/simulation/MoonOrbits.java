package dev.vanadium.space.simulation;

import dev.vanadium.space.CelestialSystem;
import dev.vanadium.space.LunarOrbit;
import net.minecraft.world.phys.Vec3;

import java.util.Comparator;
import java.util.List;

/** Initial conditions for a displaced moon. Normal simulation never constrains an orbit. */
final class MoonOrbits {
	private static final double FIT_RADII = 4;
	private static final double CLEARANCE_MARGIN = 1.1;

	private MoonOrbits() {}

	static double minimum(BodyDefinition parent, BodyDefinition moon) {
		return LunarOrbit.minimumDistance((int) Math.ceil(parent.radius()), (int) Math.floor(parent.rounding()),
			(int) Math.ceil(moon.radius()));
	}

	/** Four radii is a placement preference, not a new collision or travel boundary. */
	private static double fitDistance(BodyDefinition parent, BodyDefinition moon) {
		return Math.max(FIT_RADII * parent.radius(), minimum(parent, moon) * CLEARANCE_MARGIN);
	}

	/** Old drafts kept the 24-chunk preset's relative motion even after the Overworld grew around it. */
	static boolean hasPresetMotion(BodyDefinition parent, BodyDefinition moon) {
		var preset = SystemDefinition.defaults(192, 2, 0);
		var home = preset.body("home");
		var original = preset.body("moon");
		return parent.radius() > home.radius()
			&& moon.position().subtract(parent.position()).distanceTo(original.position().subtract(home.position())) < 1e-6
			&& moon.velocity().subtract(parent.velocity()).distanceTo(original.velocity().subtract(home.velocity())) < 1e-9;
	}

	private static boolean circularAt(Vec3 r, Vec3 v, double mu, double distance, double tolerance) {
		double speed = Math.sqrt(mu / distance);
		return Math.abs(r.length() - distance) < distance * tolerance
			&& Math.abs(v.length() - speed) < speed * tolerance && Math.abs(r.dot(v)) < distance * speed * tolerance;
	}

	/** Only upgrade the old clearance-only repair while it is still in that nearly circular orbit. */
	static boolean legacyFit(BodyDefinition parent, BodyDefinition moon) {
		double old = minimum(parent, moon) * CLEARANCE_MARGIN;
		Vec3 r = moon.position().subtract(parent.position()), v = moon.velocity().subtract(parent.velocity());
		return Math.max(old, r.length()) < FIT_RADII * parent.radius() - 1e-6
			&& circularAt(r, v, parent.mass() + moon.mass(), old, 0.01);
	}

	/** A larger parent can pull a previously circular orbit into the surface even if it starts outside. */
	static boolean needsFit(BodyDefinition previous, BodyDefinition parent, BodyDefinition moon) {
		Vec3 r = moon.position().subtract(parent.position()), v = moon.velocity().subtract(parent.velocity());
		double mu = parent.mass() + moon.mass();
		Vec3 h = r.cross(v);
		double eccentricity = v.cross(h).scale(1 / mu).subtract(CelestialSystem.unit(r)).length();
		double periapsis = h.lengthSqr() / (mu * (1 + eccentricity));
		if (periapsis < minimum(parent, moon) - 1e-6) return true;
		// A second, smaller resize can leave the previous automatic orbit clear but too close.
		// Respect safe manual positions and velocities, including edits in this same transaction.
		return r.length() < FIT_RADII * parent.radius() - 1e-6
			&& circularAt(r, v, previous.mass() + moon.mass(), fitDistance(previous, moon), 1e-9);
	}

	static BodyDefinition fit(BodyDefinition parent, BodyDefinition moon, List<BodyDefinition> bodies) {
		Vec3 offset = moon.position().subtract(parent.position());
		Vec3 radial = offset.lengthSqr() == 0 ? CelestialSystem.U : CelestialSystem.unit(offset);
		Vec3 velocity = moon.velocity().subtract(parent.velocity());
		Vec3 tangent = radial.cross(velocity).cross(radial);
		if (tangent.lengthSqr() <= velocity.lengthSqr() * 1e-24) {
			Vec3 axis = Math.abs(radial.dot(CelestialSystem.AXIS)) < 0.99 ? CelestialSystem.AXIS : CelestialSystem.V;
			tangent = radial.cross(axis);
		}
		// Allow for perturbations and keep newly fitted siblings out of the same orbital shell.
		double distance = Math.max(offset.length(), fitDistance(parent, moon));
		var siblings = bodies.stream().filter(b -> b.kind() == BodyDefinition.Kind.MOON
			&& b.parent().equals(parent.id()) && !b.id().equals(moon.id()))
			.sorted(Comparator.comparingDouble(b -> b.position().distanceTo(parent.position()))).toList();
		for (var sibling : siblings) {
			double orbit = sibling.position().distanceTo(parent.position());
			double gap = moon.outerRadius() + sibling.outerRadius() + LunarOrbit.TRAVEL_GAP;
			if (Math.abs(orbit - distance) < gap) distance = orbit + gap;
		}
		double speed = Math.sqrt((parent.mass() + moon.mass()) / distance);
		return moon.withMotion(parent.position().add(radial.scale(distance)),
			parent.velocity().add(CelestialSystem.unit(tangent).scale(speed)), moon.spin(), moon.orientation());
	}
}
