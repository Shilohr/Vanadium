package dev.vanadium.client;

import dev.vanadium.space.CelestialSystem;
import org.joml.Quaterniond;
import org.jspecify.annotations.Nullable;

/** Body-to-space orientations at the same two tick boundaries as the camera's look. */
final class CelestialFrameHistory {
	private Object frame;
	private long revision;
	private double ticks, lastRate, peakRate;
	private Quaterniond previous, current;

	void reset() { frame = null; previous = current = null; }

	Quaterniond sample(CelestialSystem system, CelestialSystem.Body body, long revision, double ticks, double rate) {
		var rotation = system.rotation(body, ticks);
		double elapsed = ticks - this.ticks;
		boolean snapshot = this.revision != revision;
		// A snapshot can land on either side of a client tick. Allow two ticks of
		// catch-up, including a final tick at the old rate when the clock slows.
		double lead = snapshot ? Math.ceil(peakRate) : 0;
		if (elapsed < -lead || elapsed > 2 * Math.ceil(Math.max(lastRate, rate))) reset();
		if (frame == system && snapshot) {
			// Routine snapshots bump the revision too. Keep both endpoints if the
			// observed rotation agrees with the spin, even for accelerated clocks.
			var spin = system.angularVelocity(body);
			var expected = new Quaterniond(current).integrate(elapsed, spin.x, spin.y, spin.z).normalize();
			if (Math.abs(expected.dot(rotation)) > 1 - 1.0E-12) {
				// Prediction may have run one step past a pause or slowdown.
				// Hold that last turn until the simulation catches up.
				if (elapsed < 0) {
					previous = current;
					return new Quaterniond();
				}
				this.revision = revision;
			}
		}
		peakRate = frame == system && !snapshot ? Math.max(peakRate, rate) : rate;
		this.ticks = ticks;
		lastRate = rate;
		return sample(system, revision, rotation);
	}

	Quaterniond sample(Object frame, long revision, Quaterniond rotation) {
		boolean continuous = current != null && this.frame == frame && this.revision == revision;
		var next = new Quaterniond(rotation);
		previous = continuous ? current : next;
		current = next;
		this.frame = frame; this.revision = revision;
		return continuous ? new Quaterniond(current).conjugate().mul(previous) : new Quaterniond();
	}

	@Nullable Quaterniond interpolated(Object frame, float partialTicks) {
		if (this.frame != frame || current == null) return null;
		return new Quaterniond(previous).slerp(current, partialTicks);
	}
}
