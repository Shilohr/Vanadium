package dev.vanadium.cube;

import net.minecraft.world.phys.Vec3;

/** Point-mass orbital mechanics in blocks and ticks. The reference surface acceleration calibrates each planet. */
public final class SpaceGravity {
	public static final double REFERENCE_GRAVITY = 0.08;
	private final double parameter;

	public SpaceGravity(double radius) {
		this(radius, REFERENCE_GRAVITY);
	}

	public SpaceGravity(double radius, double gravity) {
		requirePositive(radius);
		requirePositive(gravity);
		this.parameter = gravity * radius * radius;
	}

	/** GM, in blocks cubed per tick squared. Constant reference gravity makes effective mass scale with radius squared. */
	public double parameter() {
		return this.parameter;
	}

	/** Absolute acceleration, independent of the falling entity's vanilla gravity constant. */
	public Vec3 acceleration(Vec3 position) {
		double distance = Math.hypot(Math.hypot(position.x, position.y), position.z);
		// The surface model owns the interior. A center sample still has a well-defined, finite fallback.
		if (distance == 0.0) {
			return Vec3.ZERO;
		}
		return position.scale(-this.parameter / distance / distance / distance);
	}

	/** Tangential launch speed for a circular orbit wholly outside the atmosphere and gravity transition. */
	public double circularSpeed(double distance) {
		requirePositive(distance);
		return Math.sqrt(this.parameter / distance);
	}

	public double escapeSpeed(double distance) {
		return Math.sqrt(2.0) * this.circularSpeed(distance);
	}

	/** Orbital period in ticks; divide by 20 for seconds at the normal tick rate. */
	public double circularPeriod(double distance) {
		return 2.0 * Math.PI * distance / this.circularSpeed(distance);
	}

	private static void requirePositive(double value) {
		if (!Double.isFinite(value) || value <= 0.0) {
			throw new IllegalArgumentException("Orbital radius must be finite and positive");
		}
	}
}
