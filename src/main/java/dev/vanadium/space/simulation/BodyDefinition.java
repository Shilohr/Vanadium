package dev.vanadium.space.simulation;

import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;

/** Initial conditions in blocks and shared-clock ticks. Mass is expressed as GM (G = 1 in simulation units). */
public record BodyDefinition(String id, String name, Kind kind, String parent, double radius, double rounding,
		double mass, long seed, Material material, Vec3 position, Vec3 velocity, Vec3 spin, Quaterniond orientation) {
	public enum Kind { STAR, PLANET, MOON, FRAGMENT, DEBRIS }

	public enum Material {
		TEMPERATE(0x759e62, 1, 0.02), ROCK(0x99948c, 1, 0.02), ICE(0xa9d6e8, 0.35, 0.006),
		IRON(0xa68776, 2.6, 0.05), STELLAR(0xffdd8a, 0.01, 0);
		public final int color;
		public final double density, strength;
		Material(int color, double density, double strength) {
			this.color = color;
			this.density = density;
			this.strength = strength;
		}
	}

	public BodyDefinition {
		if (id == null || !id.matches("[a-z][a-z0-9_]{0,63}") || name == null || name.isBlank() || name.length() > 80
			|| kind == null || parent == null || material == null || !finite(radius, rounding, mass)
			|| radius <= 0 || radius > 1e12 || rounding < 0 || rounding > radius || mass <= 0 || mass > 1e30
			|| !finite(position) || !finite(velocity) || !finite(spin) || orientation == null
			|| !finite(orientation.x, orientation.y, orientation.z, orientation.w) || orientation.lengthSquared() < 1e-20)
			throw new IllegalArgumentException("Invalid celestial body " + id);
		orientation = new Quaterniond(orientation);
		if (Math.abs(orientation.lengthSquared() - 1) > 1e-12) orientation.normalize();
	}

	@Override public Quaterniond orientation() { return new Quaterniond(orientation); }
	public boolean landable() { return kind != Kind.STAR && kind != Kind.DEBRIS && radius >= 3; }
	public boolean atmosphere() { return material == Material.TEMPERATE; }
	public double surfaceGravity() { return mass / (radius * radius); }
	public double outerRadius() { return Math.sqrt(3) * (radius - rounding) + rounding; }
	public double inertia() { return inertia(mass, radius, rounding); }

	/** Smoothly interpolates the isotropic moment of a solid cube and sphere. */
	public static double inertia(double mass, double radius, double rounding) {
		return mass * radius * radius * (2.0 / 3 - (4.0 / 15) * rounding / radius);
	}

	public BodyDefinition withMotion(Vec3 position, Vec3 velocity, Vec3 spin, Quaterniond orientation) {
		return new BodyDefinition(id, name, kind, parent, radius, rounding, mass, seed, material, position, velocity, spin, orientation);
	}

	public BodyDefinition withSeed(long seed) {
		return new BodyDefinition(id, name, kind, parent, radius, rounding, mass, seed, material, position, velocity, spin, orientation);
	}

	public BodyDefinition withProperties(String name, double radius, double rounding, double gravity, Material material) {
		return new BodyDefinition(id, name, kind, parent, radius, rounding, gravity * radius * radius,
			seed, material, position, velocity, spin, orientation);
	}

	public static boolean finite(Vec3 v) { return v != null && finite(v.x, v.y, v.z); }
	public static boolean finite(double... values) {
		for (double value : values) if (!Double.isFinite(value)) return false;
		return true;
	}
}
