package dev.vanadium.cube;

/**
 * Newtonian attraction of a uniform solid cube of half width 1, centered on the origin. Positions are measured in
 * cube radii and acceleration in units of the pull at a face center. Scaling a planet therefore keeps ordinary
 * Minecraft gravity at its face centers, while retaining the direction and relative strength of the physical field.
 *
 * <p>Integrating the component along one axis leaves the difference of two rectangle potentials. Their corner
 * primitive is y log(z + r) + z log(y + r) - |x| atan(yz / (|x| r)). See Chappell et al.,
 * "The gravitational field of a cube", section II.3, https://arxiv.org/abs/1206.3857.
 */
public final class CuboidGravity {
	private static final double FACE_PULL = -component(1.0, 0.0, 0.0);
	/** Beyond this range the first non-spherical term, of relative order distance^-4, is negligible. */
	private static final double FAR_START = 32.0;
	private static final double FAR_END = 64.0;

	private CuboidGravity() {}

	public record Pull(double x, double y, double z) {
		public double length() {
			return Math.hypot(Math.hypot(this.x, this.y), this.z);
		}
	}

	/** Includes the strength. At the center the result is zero, which has no preferred direction. */
	public static Pull sample(double x, double y, double z) {
		if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
			throw new IllegalArgumentException("Gravity position must be finite");
		}
		double distance = Math.hypot(Math.hypot(x, y), z);
		// The corner sum subtracts large, nearly equal terms far away. Blend into the cube's monopole before that
		// cancellation loses precision. The blend also makes the numerical approximation continuous at both ends.
		if (distance >= FAR_END) {
			return distant(x, y, z, distance);
		}
		Pull exact = new Pull(component(x, y, z) / FACE_PULL, component(y, x, z) / FACE_PULL, component(z, x, y) / FACE_PULL);
		if (distance <= FAR_START) {
			return exact;
		}
		Pull far = distant(x, y, z, distance);
		double t = (distance - FAR_START) / (FAR_END - FAR_START);
		double weight = t * t * (3.0 - 2.0 * t);
		return new Pull(
			exact.x + weight * (far.x - exact.x),
			exact.y + weight * (far.y - exact.y),
			exact.z + weight * (far.z - exact.z)
		);
	}

	private static Pull distant(double x, double y, double z, double distance) {
		double strength = 8.0 / FACE_PULL / distance / distance;
		return new Pull(-x / distance * strength, -y / distance * strength, -z / distance * strength);
	}

	private static double component(double x, double y, double z) {
		return rectangle(-1.0 - x, y, z) - rectangle(1.0 - x, y, z);
	}

	private static double rectangle(double distance, double y, double z) {
		double d = Math.abs(distance);
		return primitive(d, 1.0 - y, 1.0 - z) - primitive(d, -1.0 - y, 1.0 - z)
			- primitive(d, 1.0 - y, -1.0 - z) + primitive(d, -1.0 - y, -1.0 - z);
	}

	private static double primitive(double d, double y, double z) {
		double r = Math.hypot(Math.hypot(d, y), z);
		// At a face, edge or corner the limits of 0 log(0) and d atan(...) are zero. Taking those limits explicitly
		// avoids NaNs exactly where entities cross seams. A nonnegative d gives atan2 its principal atan branch.
		return logTerm(y, z, d, r) + logTerm(z, y, d, r) - (d == 0.0 ? 0.0 : d * Math.atan2(y * z, d * r));
	}

	private static double logTerm(double coefficient, double other, double d, double r) {
		if (coefficient == 0.0) {
			return 0.0;
		}
		// r + other loses its small positive part when other is negative. Rationalize it before taking the log,
		// using log(hypot(...)) rather than a squared distance that can underflow close to an edge.
		double logarithm = other >= 0.0 ? Math.log(r + other)
			: 2.0 * Math.log(Math.hypot(d, coefficient)) - Math.log(r - other);
		return coefficient * logarithm;
	}
}
