package dev.vanadium.space;

import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;

/** A fixed heliocentric rounded cube; dimensions are normalized to a half-width of one. */
public final class SolarShape {
	public static final double ROUNDING = 0.08;
	private static final double CORE = 1 - ROUNDING;
	private static final Quaterniond FROM_SPACE = new Quaterniond().rotationTo(
		-CelestialSystem.U.x, -CelestialSystem.U.y, -CelestialSystem.U.z,
		1 / Math.sqrt(3), 1 / Math.sqrt(3), 1 / Math.sqrt(3));

	private SolarShape() {}
	public static Quaterniond fromSpace() { return new Quaterniond(FROM_SPACE); }

	/** Fit the reference corner-on silhouette, excluding bloom, to vanilla's bright solar body. */
	public static double halfWidth(double distance) {
		double angle = CelestialSystem.SUN_ANGULAR_RADIUS;
		return distance / (CORE / Math.sqrt(3) + Math.sqrt(8.0 / 3) * CORE / Math.tan(angle) + ROUNDING / Math.sin(angle));
	}

	/** Angular bound of the convex hull of eight rounded corners, at the actual observer position. */
	public static double angularRadius(Vec3 origin) {
		double distance = origin.length();
		Vec3 view = origin.normalize();
		double largest = 0;
		for (int i = 0; i < 8; i++) {
			Vec3 corner = new Vec3((i & 1) == 0 ? CORE : -CORE, (i & 2) == 0 ? CORE : -CORE, (i & 4) == 0 ? CORE : -CORE);
			double forward = distance - corner.dot(view);
			double side = corner.cross(view).length();
			largest = Math.max(largest, Math.atan2(side, forward) + Math.asin(Math.min(1, ROUNDING / Math.hypot(side, forward))));
		}
		return Math.min(1.5, largest);
	}

	public static boolean intersects(Vec3 o, Vec3 d) {
		return intersection(o, d) >= 0;
	}

	/** Equal projected-area emitter points, prepared once per view rather than traced in every air/cloud sample. */
	public static Vec3[] samples(Vec3 origin, int count) {
		Vec3 direction = origin.reverse().normalize();
		Vec3 side = direction.cross(Math.abs(direction.y) < 0.9 ? new Vec3(0, 1, 0) : new Vec3(1, 0, 0)).normalize();
		Vec3 up = side.cross(direction).normalize();
		double spread = Math.tan(angularRadius(origin));
		var points = new java.util.ArrayList<Vec3>();
		for (int i = 0; i < 256; i++) {
			double r = Math.sqrt((i + 0.5) / 256.0) * spread, angle = i * 2.399963229728653;
			Vec3 ray = direction.add(side.scale(r * Math.cos(angle))).add(up.scale(r * Math.sin(angle))).normalize();
			double distance = intersection(origin, ray);
			if (distance >= 0) points.add(origin.add(ray.scale(distance)));
		}
		Vec3[] result = new Vec3[count];
		for (int i = 0; i < count; i++)
			result[i] = points.isEmpty() ? Vec3.ZERO : points.get((int) ((i + 0.5) * points.size() / count));
		return result;
	}

	private static double intersection(Vec3 o, Vec3 d) {
		double near = 0, far = Double.POSITIVE_INFINITY;
		double[] origin = {o.x, o.y, o.z}, direction = {d.x, d.y, d.z};
		for (int axis = 0; axis < 3; axis++) {
			if (Math.abs(direction[axis]) < 1e-12) {
				if (Math.abs(origin[axis]) > 1) return -1;
			} else {
				double a = (-1 - origin[axis]) / direction[axis], b = (1 - origin[axis]) / direction[axis];
				near = Math.max(near, Math.min(a, b));
				far = Math.min(far, Math.max(a, b));
			}
		}
		for (int i = 0; i < 48 && near <= far; i++) {
			double x = Math.abs(o.x + d.x * near) - CORE;
			double y = Math.abs(o.y + d.y * near) - CORE;
			double z = Math.abs(o.z + d.z * near) - CORE;
			double a = Math.max(x, 0), b = Math.max(y, 0), c = Math.max(z, 0);
			double gap = Math.sqrt(a * a + b * b + c * c) + Math.min(Math.max(x, Math.max(y, z)), 0) - ROUNDING;
			if (gap < 1e-5) return near;
			near += gap;
		}
		return -1;
	}
}
