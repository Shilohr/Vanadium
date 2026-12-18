package dev.vanadium.client;

import org.joml.Quaterniond;
import org.joml.Quaternionf;
import org.joml.Quaternionfc;
import org.joml.Vector3d;
import org.joml.Vector3fc;

/**
 * An inertial up reference for gaze or controls, stored in cube-world coordinates rather than a storage face. Only automatic
 * changes of up enter the spring; mouse input is applied separately. Parallel transport avoids a heading change
 * when gravity supplies a new up but no new forward.
 */
public final class GravityView {
	private final double response;
	private final double decay;
	private final Quaterniond previous = new Quaterniond();
	private final Quaterniond current = new Quaterniond();
	private final Vector3d velocity = new Vector3d();

	/** At 20 Hz, follow 95% of a sudden change of up in about half a second. */
	public GravityView() {
		this(0.5);
	}

	public GravityView(double response) {
		this.response = response;
		this.decay = Math.exp(-response);
	}

	public void reset(Quaternionfc frame) {
		current.set(frame).normalize();
		previous.set(current);
		velocity.zero();
	}

	/** One simulation tick. The target's heading is deliberately irrelevant: gravity defines only up. */
	public void tick(Quaternionfc target) {
		previous.set(current);
		Vector3d up = current.transform(new Vector3d(0, 1, 0));
		Vector3d wanted = new Quaterniond(target).transform(new Vector3d(0, 1, 0)).normalize();
		Vector3d axis = new Vector3d(up).cross(wanted);
		double sine = axis.length();
		double cosine = Math.clamp(up.dot(wanted), -1.0, 1.0);
		double angle = Math.atan2(sine, cosine);
		if (sine > 1.0E-12) {
			axis.div(sine);
		} else {
			// Even a reversal has a definite axis in the retained frame.
			current.transform(new Vector3d(1, 0, 0), axis);
		}
		if (angle < 1.0E-8 && velocity.lengthSquared() < 1.0E-16) {
			if (angle > 0.0) {
				current.premul(new Quaterniond().rotationAxis(angle, axis.x, axis.y, axis.z)).normalize();
			}
			velocity.zero();
			return;
		}
		Vector3d error = axis.mul(angle);
		// Exact critically damped spring for a fixed target during this tick, in its tangent rotation space.
		Vector3d nextError = new Vector3d(error).mul(1.0 + response).sub(velocity).mul(decay);
		velocity.mul(1.0 - response).fma(response * response, error).mul(decay);
		Vector3d step = error.sub(nextError);
		double turn = step.length();
		if (turn > 1.0E-12) {
			step.div(turn);
			current.premul(new Quaterniond().rotationAxis(turn, step.x, step.y, step.z)).normalize();
		}
		// Rotation about up would introduce a heading drift that gravity cannot justify.
		current.transform(new Vector3d(0, 1, 0), up);
		velocity.fma(-velocity.dot(up), up);
	}

	/**
	 * Bound the visible roll as well as damping the surface normal. Near an oblique view, a small normal change can
	 * otherwise become a large screen rotation. Correct around the look instead of shortening the normal's path:
	 * that lets the reference pass a viewing pole without getting stuck and then flipping its projected up.
	 */
	public void tick(Quaternionfc target, Vector3fc look, double maxRoll) {
		tick(target);
		Vector3d forward = new Vector3d(look).normalize();
		Vector3d before = projectedUp(previous, forward);
		Vector3d after = projectedUp(current, forward);
		if (before.lengthSquared() < 1.0E-12 || after.lengthSquared() < 1.0E-12) {
			return;
		}
		double roll = Math.atan2(new Vector3d(before).cross(after).dot(forward), before.dot(after));
		if (Math.abs(roll) > maxRoll) {
			current.premul(new Quaterniond().rotationAxis(Math.clamp(roll, -maxRoll, maxRoll) - roll, forward.x, forward.y, forward.z)).normalize();
			velocity.zero();
		}
	}

	private static Vector3d projectedUp(Quaterniond frame, Vector3d forward) {
		Vector3d up = frame.transform(new Vector3d(0, 1, 0));
		return up.fma(-up.dot(forward), forward);
	}

	/** Rendering only reads history; calling this at a higher frame rate cannot change the simulation. */
	public Quaternionf frame(float partialTicks) {
		return new Quaternionf(previous.slerp(current, Math.clamp(partialTicks, 0.0F, 1.0F), new Quaterniond()));
	}
}
