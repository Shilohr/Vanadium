package dev.vanadium.space.simulation;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import dev.vanadium.space.CelestialSystem;
import dev.vanadium.space.LunarOrbit;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

/** Immutable editor draft. The live simulation owns a separate copy of all initial conditions. */
public record SystemDefinition(List<BodyDefinition> bodies) {
	public static final int MAX_INITIAL_BODIES = 32;
	public static final int TERRAIN_SLOTS = 64;
	public static final Codec<SystemDefinition> CODEC = Codec.STRING.comapFlatMap(text -> {
		try { return DataResult.success(SimulationJson.definition(text)); }
		catch (RuntimeException e) { return DataResult.error(() -> "Invalid solar system: " + e.getMessage()); }
	}, SimulationJson::write);

	public SystemDefinition {
		bodies = List.copyOf(bodies);
		if (bodies.size() < 2 || bodies.size() > MAX_INITIAL_BODIES) throw new IllegalArgumentException("A system needs 2–32 initial bodies");
		var ids = new HashSet<String>();
		for (var body : bodies) if (!ids.add(body.id())) throw new IllegalArgumentException("Duplicate body ID");
		if (bodies.stream().filter(b -> b.kind() == BodyDefinition.Kind.STAR).count() != 1
			|| bodies.stream().noneMatch(b -> b.id().equals("home") && b.kind() == BodyDefinition.Kind.PLANET))
			throw new IllegalArgumentException("A system needs one star and a starting planet");
		for (var body : bodies) {
			var visited = new HashSet<String>();
			var parent = body;
			while (!parent.parent().isEmpty()) {
				if (!visited.add(parent.id())) throw new IllegalArgumentException("Cyclic body ancestry");
				String key = parent.parent();
				parent = bodies.stream().filter(b -> b.id().equals(key)).findFirst()
					.orElseThrow(() -> new IllegalArgumentException("Unknown parent " + key));
			}
		}
	}

	public BodyDefinition body(String id) {
		return bodies.stream().filter(b -> b.id().equals(id)).findFirst().orElseThrow(() -> new IllegalArgumentException("Unknown body " + id));
	}

	public BodyDefinition star() { return bodies.stream().filter(b -> b.kind() == BodyDefinition.Kind.STAR).findFirst().orElseThrow(); }

	public List<BodyDefinition> roots() { return bodies.stream().filter(b -> b.parent().isEmpty()).toList(); }

	public SystemDefinition replace(BodyDefinition replacement) {
		return new SystemDefinition(bodies.stream().map(b -> b.id().equals(replacement.id()) ? replacement : b).toList());
	}

	/** Moving a parent in the editor carries its children while retaining their relative orbital conditions. */
	public SystemDefinition relocate(BodyDefinition replacement) {
		var original = body(replacement.id());
		Vec3 shift = replacement.position().subtract(original.position()), boost = replacement.velocity().subtract(original.velocity());
		var family = new HashSet<String>();
		family.add(original.id());
		boolean changed;
		do {
			changed = false;
			for (var b : bodies) if (family.contains(b.parent())) changed |= family.add(b.id());
		} while (changed);
		return new SystemDefinition(bodies.stream().map(b -> b.id().equals(replacement.id()) ? replacement
			: family.contains(b.id()) ? b.withMotion(b.position().add(shift), b.velocity().add(boost), b.spin(), b.orientation()) : b).toList());
	}

	public SystemDefinition remove(String id) {
		if (id.equals("home") || body(id).kind() == BodyDefinition.Kind.STAR) return this;
		var removed = new HashSet<String>();
		removed.add(id);
		boolean changed;
		do {
			changed = false;
			for (var b : bodies) if (removed.contains(b.parent())) changed |= removed.add(b.id());
		} while (changed);
		return new SystemDefinition(bodies.stream().filter(b -> !removed.contains(b.id())).toList());
	}

	public SystemDefinition add(String parentId, boolean moon) {
		if (bodies.size() >= MAX_INITIAL_BODIES) throw new IllegalArgumentException("The editor supports 32 initial bodies");
		var parent = body(parentId);
		int number = 1;
		while (true) {
			String candidate = "body_" + number;
			if (bodies.stream().noneMatch(b -> b.id().equals(candidate))) break;
			number++;
		}
		double radius = Math.max(3, Math.min(500000, moon ? parent.radius() * 0.18 : body("home").radius()));
		double rounding = Math.min(radius * 0.5, Math.max(2, radius * 0.025));
		if (!moon) rounding = Math.min(96, Math.round(rounding));
		double mass = 0.08 * (moon ? 1.0 / 6 : 1) * radius * radius;
		double distance;
		if (moon) distance = Math.max(parent.outerRadius() + radius * 2 + 1600, parent.radius() * (5 + number));
		else distance = bodies.stream().filter(b -> b.parent().equals(parentId))
			.mapToDouble(b -> b.position().distanceTo(parent.position())).max().orElse(parent.radius() * 8) * 1.65;
		double angle = number * 2.399963229728653;
		Vec3 radial = CelestialSystem.U.scale(Math.cos(angle)).add(CelestialSystem.V.scale(Math.sin(angle)));
		Vec3 position = parent.position().add(radial.scale(distance));
		Vec3 velocity = parent.velocity().add(CelestialSystem.AXIS.cross(radial).scale(-Math.sqrt((parent.mass() + mass) / distance)));
		Vec3 spin = defaultSpin(CelestialSystem.AXIS, 2 * Math.PI / CelestialSystem.DAY);
		var list = new ArrayList<>(bodies);
		list.add(new BodyDefinition("body_" + number, nextName(moon),
			moon ? BodyDefinition.Kind.MOON : BodyDefinition.Kind.PLANET, parentId, radius, rounding, mass,
			parent.seed() + number * 0x9e3779b97f4a7c15L, moon ? BodyDefinition.Material.ROCK : BodyDefinition.Material.TEMPERATE,
			position, velocity, spin, new Quaterniond()));
		return new SystemDefinition(list);
	}

	/** Display numbering is independent of stable IDs and of additions of the other kind. */
	private String nextName(boolean moon) {
		String prefix = moon ? "Moon" : "Overworld";
		int number = (int) bodies.stream().filter(b -> b.kind() == (moon ? BodyDefinition.Kind.MOON : BodyDefinition.Kind.PLANET)).count() + 1;
		// Retain the visible sequence after removals, and avoid collisions with custom names of any kind.
		for (var body : bodies) {
			if (body.name().startsWith(prefix + " ")) {
				try {
					int existing = Integer.parseInt(body.name().substring(prefix.length() + 1));
					if (existing > 0 && existing < Integer.MAX_VALUE) number = Math.max(number, existing + 1);
				} catch (NumberFormatException ignored) {}
			}
		}
		while (true) {
			String name = prefix + " " + number;
			if (bodies.stream().noneMatch(b -> b.name().equalsIgnoreCase(name))) return name;
			number++;
		}
	}

	public SystemDefinition withHomeSize(int radius, int rounding) {
		return replace(body("home").withProperties(body("home").name(), radius, rounding,
			body("home").surfaceGravity(), body("home").material())).fitMoonsAfterResize(this);
	}

	/** Fit after all pending fields have been applied, so the orbit uses the final relative motion and mass. */
	public SystemDefinition fitMoonsAfterResize(SystemDefinition previous) {
		var result = this;
		for (var child : bodies) {
			if (child.kind() != BodyDefinition.Kind.MOON || child.parent().isEmpty()) continue;
			var parent = result.body(child.parent());
			if (parent.kind() == BodyDefinition.Kind.STAR) continue;
			var old = previous.body(parent.id());
			if (parent.radius() <= old.radius() && parent.outerRadius() <= old.outerRadius()) continue;
			var moon = result.body(child.id());
			if (MoonOrbits.needsFit(old, parent, moon))
				result = result.relocate(MoonOrbits.fit(parent, moon, result.bodies));
		}
		return result;
	}

	/** Creation-only reseeding retains each stable body's deterministic offset and all physical edits. */
	public SystemDefinition withSeed(long seed) {
		long delta = seed - body("home").seed();
		if (delta == 0) return this;
		return new SystemDefinition(bodies.stream().map(b -> b.withSeed(b.seed() + delta)).toList());
	}

	/** Apply the longer period only when creating a body. Saved spins and explicit edits are absolute. */
	private static Vec3 defaultSpin(Vec3 axis, double angularSpeed) {
		return axis.scale(-angularSpeed / CelestialSystem.DEFAULT_ROTATION_PERIOD_SCALE);
	}

	public static SystemDefinition defaults(int radius, int rounding, long seed) {
		var old = new CelestialSystem(radius, rounding, seed);
		Vec3 planet = old.position(CelestialSystem.Body.PLANET, 0);
		Vec3 moon = old.position(CelestialSystem.Body.MOON, 0);
		Vec3 pv = old.velocity(CelestialSystem.Body.PLANET, 0);
		Vec3 moonRadial = moon.subtract(planet).normalize();
		Vec3 moonAxis = CelestialSystem.rotate(new Quaterniond().rotationAxis(Math.toRadians(5),
			CelestialSystem.U.x, CelestialSystem.U.y, CelestialSystem.U.z), CelestialSystem.AXIS);
		double moonSpeed = Math.sqrt((old.planetMu + old.moonMu) / old.lunarRadius);
		double moonOmega = moonSpeed / old.lunarRadius;
		var result = List.of(
			new BodyDefinition("sun", "Sun", BodyDefinition.Kind.STAR, "", old.sunRadius, old.sunRadius, old.sunMu,
				seed, BodyDefinition.Material.STELLAR, Vec3.ZERO, Vec3.ZERO, Vec3.ZERO, new Quaterniond()),
			new BodyDefinition("home", "Overworld", BodyDefinition.Kind.PLANET, "sun", radius, rounding, old.planetMu,
				seed, BodyDefinition.Material.TEMPERATE, planet, pv, defaultSpin(CelestialSystem.AXIS, 2 * Math.PI / old.spinPeriod),
				old.rotation(CelestialSystem.Body.PLANET, 0)),
			new BodyDefinition("moon", "Moon", BodyDefinition.Kind.MOON, "home", old.moonRadius, old.moonRounding, old.moonMu,
				seed, BodyDefinition.Material.ROCK, moon, pv.add(moonAxis.cross(moonRadial).scale(-moonSpeed)),
				defaultSpin(CelestialSystem.MOON_AXIS, moonOmega), old.rotation(CelestialSystem.Body.MOON, 0)));
		return new SystemDefinition(result).barycentric();
	}

	public SystemDefinition barycentric() {
		double mass = bodies.stream().mapToDouble(BodyDefinition::mass).sum();
		Vec3 center = Vec3.ZERO, velocity = Vec3.ZERO;
		for (var b : bodies) {
			center = center.add(b.position().scale(b.mass() / mass));
			velocity = velocity.add(b.velocity().scale(b.mass() / mass));
		}
		Vec3 p = center, v = velocity;
		return new SystemDefinition(bodies.stream().map(b -> b.withMotion(b.position().subtract(p), b.velocity().subtract(v), b.spin(), b.orientation())).toList());
	}

	public interface Holder {
		SystemDefinition vanadium$solarSystem();
		void vanadium$setSolarSystem(SystemDefinition system);
	}
}
