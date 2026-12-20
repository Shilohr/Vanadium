package dev.vanadium.space.simulation;

import dev.vanadium.space.CelestialSystem;
import dev.vanadium.space.LunarOrbit;
import net.minecraft.world.phys.Vec3;

import java.util.Comparator;
import java.util.List;

/** Initial conditions for a displaced moon. Normal simulation never constrains an orbit. */
final class MoonOrbits {
	private MoonOrbits() {}

	static double minimum(BodyDefinition parent, BodyDefinition moon) {
		return LunarOrbit.minimumDistance((int) Math.ceil(parent.radius()), (int) Math.floor(parent.rounding()),
			(int) Math.ceil(moon.radius()));
	}

	/** A larger parent can pull a previously circular orbit into the surface even if it starts outside. */
	static boolean clears(BodyDefinition parent, BodyDefinition moon) {
		Vec3 r = moon.position().subtract(parent.position()), v = moon.velocity().subtract(parent.velocity());
		double mu = parent.mass() + moon.mass();
		Vec3 h = r.cross(v);
		double eccentricity = v.cross(h).scale(1 / mu).subtract(CelestialSystem.unit(r)).length();
		double periapsis = h.lengthSqr() / (mu * (1 + eccentricity));
		return periapsis >= minimum(parent, moon) - 1e-6;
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
		double distance = Math.max(offset.length(), minimum(parent, moon) * 1.1);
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
