package dev.vanadium.space.simulation;

import dev.vanadium.space.CelestialSystem;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;

/** Exact distance between oriented core boxes, dilated by their rounding radii. */
record BodyContact(double gap, Vec3 normal, Vec3 armA, Vec3 armB) {
	static double tolerance(OrbitalBody a, OrbitalBody b) {
		return Math.max(1e-9, Math.max(a.radius(), b.radius()) * 1e-10);
	}

	double speed(OrbitalBody a, OrbitalBody b) {
		return b.velocity.subtract(a.velocity).add(b.spin().cross(armB)).subtract(a.spin().cross(armA)).dot(normal);
	}

	/** Conservative advancement of a separating plane during a constant-velocity/spin drift. */
	static double firstTime(OrbitalBody a, OrbitalBody b, double duration) {
		return firstTime(a, b, duration, false);
	}

	static double firstTime(OrbitalBody a, OrbitalBody b, double duration, boolean resolved) {
		Vec3 delta = b.position.subtract(a.position), velocity = b.velocity.subtract(a.velocity);
		double bound = a.definition.outerRadius() + b.definition.outerRadius(), speed2 = velocity.lengthSqr();
		double nearest = speed2 == 0 ? 0 : Math.clamp(-delta.dot(velocity) / speed2, 0, duration);
		if (delta.add(velocity.scale(nearest)).lengthSqr() > bound * bound) return Double.NaN;
		var x = a.copy(); var y = b.copy();
		x.position = Vec3.ZERO; x.velocity = Vec3.ZERO;
		y.position = delta; y.velocity = velocity;
		double tolerance = tolerance(a, b);
		// Rounding spheres are invariant under rotation; only the core vertices move.
		double angularBound = Math.sqrt(3) * (a.spin().length() * (a.radius() - a.definition.rounding())
			+ b.spin().length() * (b.radius() - b.definition.rounding()));
		double motionBound = angularBound + velocity.length();
		double time = 0;
		boolean leaving = resolved;
		while (time <= duration) {
			if (Thread.currentThread().isInterrupted()) throw new java.util.concurrent.CancellationException();
			y.position = delta.add(velocity.scale(time));
			x.orientation.set(a.orientation); y.orientation.set(b.orientation);
			rotate(x, time); rotate(y, time);
			var contact = between(x, y);
			if (contact.gap <= tolerance) {
				if (!leaving && !(time == 0 && contact.gap >= -tolerance && contact.speed(x, y) >= 0)) return time;
				leaving = true;
				// Fixed convex shapes translated on a line have one contact interval.
				// Once handled, this interval cannot contain another entry.
				if (angularBound == 0) return Double.NaN;
			} else leaving = false;
			// Signed distance to the convex Minkowski sum changes by at most the
			// relative vertex motion. Skip the proven interior of an existing overlap,
			// then resume separating-plane advancement near its boundary.
			double advance = leaving && contact.gap < -tolerance ? -contact.gap / motionBound
				: planeAdvance(x, y, contact.normal);
			if (!Double.isFinite(advance)) return Double.NaN;
			if (advance == 0) {
				// At a stationary tangent the first derivative is zero. Resolve at most
				// one geometric tolerance of motion before testing the new orientation.
				if (motionBound == 0) return Double.NaN;
				advance = tolerance / motionBound;
			}
			double next = time + advance;
			if (next <= time) next = Math.nextUp(time);
			time = next;
		}
		return Double.NaN;
	}

	/**
	 * Each rotating vertex stays below its tangent plus |omega|² |r| t²/2.
	 * Taking the first root over all vertex pairs bounds the entire support
	 * function, including corners changing identity. A separating contact can
	 * therefore leave and hit again within this drift.
	 */
	private static double planeAdvance(OrbitalBody a, OrbitalBody b, Vec3 normal) {
		var first = Box.vertices(a, Vec3.ZERO);
		var second = Box.vertices(b, Vec3.ZERO);
		Vec3 wa = a.spin(), wb = b.spin();
		// Only acceleration projected onto this plane can close its gap. Rotation
		// around the normal leaves the support unchanged (including a resting face).
		double acceleration = Math.sqrt(3) * (wa.cross(normal).length() * wa.length() * (a.radius() - a.definition.rounding())
			+ wb.cross(normal).length() * wb.length() * (b.radius() - b.definition.rounding()));
		double distance = b.position.subtract(a.position).dot(normal) - a.definition.rounding() - b.definition.rounding();
		double speed = b.velocity.subtract(a.velocity).dot(normal);
		double earliest = Double.POSITIVE_INFINITY;
		for (var p : first) for (var q : second) {
			double gap = Math.max(0, distance + q.subtract(p).dot(normal));
			double rate = speed + wb.cross(q).subtract(wa.cross(p)).dot(normal);
			double root;
			if (acceleration == 0) root = rate < 0 ? gap / -rate : Double.POSITIVE_INFINITY;
			else {
				double discriminant = Math.sqrt(rate * rate + 2 * acceleration * gap);
				root = rate > 0 ? (rate + discriminant) / acceleration
					: gap == 0 ? 0 : 2 * gap / (discriminant - rate);
			}
			earliest = Math.min(earliest, root);
		}
		return earliest;
	}

	static void rotate(OrbitalBody body, double ticks) {
		Vec3 omega = body.spin();
		double speed = omega.length();
		if (speed > 0) body.orientation.premul(new org.joml.Quaterniond().rotationAxis(speed * ticks,
			omega.x / speed, omega.y / speed, omega.z / speed)).normalize();
	}

	private record Box(Vec3 center, double half, Vec3[] axes, Vec3[] vertices) {
		Box(OrbitalBody body, Vec3 center) {
			this(center, body.radius() - body.definition.rounding(), axes(body), vertices(body, center));
		}
		double support(Vec3 n) {
			return half * (Math.abs(n.dot(axes[0])) + Math.abs(n.dot(axes[1])) + Math.abs(n.dot(axes[2])));
		}
		Vec3 closest(Vec3 point) {
			Vec3 delta = point.subtract(center), result = center;
			for (var axis : axes) result = result.add(axis.scale(Math.clamp(delta.dot(axis), -half, half)));
			return result;
		}
		Vec3 supportPoint(Vec3 n) {
			Vec3 result = center;
			for (var axis : axes) result = result.add(axis.scale(half * Math.signum(n.dot(axis))));
			return result;
		}
		private static Vec3[] axes(OrbitalBody body) {
			return new Vec3[] {CelestialSystem.rotate(body.orientation, new Vec3(1, 0, 0)),
				CelestialSystem.rotate(body.orientation, new Vec3(0, 1, 0)), CelestialSystem.rotate(body.orientation, new Vec3(0, 0, 1))};
		}
		private static Vec3[] vertices(OrbitalBody body, Vec3 center) {
			var vertices = new Vec3[8];
			double half = body.radius() - body.definition.rounding();
			for (int i = 0; i < 8; i++) vertices[i] = center.add(CelestialSystem.rotate(body.orientation,
				new Vec3((i & 1) == 0 ? -half : half, (i & 2) == 0 ? -half : half, (i & 4) == 0 ? -half : half)));
			return vertices;
		}
	}

	static BodyContact between(OrbitalBody first, OrbitalBody second) {
		// Subtract the common origin before geometric arithmetic.
		Vec3 delta = second.position.subtract(first.position);
		var a = new Box(first, Vec3.ZERO); var b = new Box(second, delta);
		var axes = new ArrayList<Vec3>();
		axes.addAll(List.of(a.axes)); axes.addAll(List.of(b.axes));
		for (var x : a.axes) for (var y : b.axes) axes.add(x.cross(y));
		double largestGap = -Double.MAX_VALUE;
		Vec3 separating = new Vec3(1, 0, 0);
		for (var axis : axes) {
			double length = axis.length();
			if (length < 1e-12) continue;
			Vec3 n = axis.scale(1 / length);
			double gap = Math.abs(delta.dot(n)) - a.support(n) - b.support(n);
			if (gap > largestGap) {
				largestGap = gap;
				separating = delta.dot(n) < 0 ? n.scale(-1) : n;
			}
		}
		double ra = first.definition.rounding(), rb = second.definition.rounding();
		if (largestGap <= 0) {
			return new BodyContact(largestGap - ra - rb, separating,
				a.supportPoint(separating).add(separating.scale(ra)),
				b.supportPoint(separating.scale(-1)).subtract(delta).subtract(separating.scale(rb)));
		}
		var closest = new Closest();
		for (var vertex : a.vertices) closest.consider(vertex, b.closest(vertex));
		for (var vertex : b.vertices) closest.consider(a.closest(vertex), vertex);
		// Every box edge changes exactly one bit of its vertex index.
		for (int i = 0; i < 8; i++) for (int axisA = 1; axisA <= 4; axisA *= 2) if ((i & axisA) == 0)
			for (int j = 0; j < 8; j++) for (int axisB = 1; axisB <= 4; axisB *= 2) if ((j & axisB) == 0)
				closest.edges(a.vertices[i], a.vertices[i | axisA], b.vertices[j], b.vertices[j | axisB]);
		double distance = Math.sqrt(closest.distance2);
		Vec3 normal = distance > 0 ? closest.b.subtract(closest.a).scale(1 / distance) : separating;
		return new BodyContact(distance - ra - rb, normal, closest.a.add(normal.scale(ra)),
			closest.b.subtract(delta).subtract(normal.scale(rb)));
	}

	private static final class Closest {
		double distance2 = Double.POSITIVE_INFINITY;
		Vec3 a, b;
		void consider(Vec3 first, Vec3 second) {
			double d = first.distanceToSqr(second);
			if (d < distance2) { distance2 = d; a = first; b = second; }
		}
		void edges(Vec3 p, Vec3 endP, Vec3 q, Vec3 endQ) {
			Vec3 u = endP.subtract(p), v = endQ.subtract(q), w = p.subtract(q);
			double uu = u.lengthSqr(), vv = v.lengthSqr(), uv = u.dot(v), uw = u.dot(w), vw = v.dot(w);
			if (uu == 0 || vv == 0) return; // Degenerate cores are covered by vertex/box distances.
			double denominator = uu * vv - uv * uv;
			double s = denominator > uu * vv * 1e-14 ? Math.clamp((uv * vw - vv * uw) / denominator, 0, 1) : 0;
			double t = (uv * s + vw) / vv;
			if (t < 0) { t = 0; s = Math.clamp(-uw / uu, 0, 1); }
			else if (t > 1) { t = 1; s = Math.clamp((uv - uw) / uu, 0, 1); }
			consider(p.add(u.scale(s)), q.add(v.scale(t)));
		}
	}
}
