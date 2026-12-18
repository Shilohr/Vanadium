package dev.vanadium.client;

import org.joml.Quaterniond;

/** Previous observed orientation, independent of a dynamic ephemeris's forward-only queries. */
final class CelestialFrameHistory {
	private Object frame;
	private long revision;
	private Quaterniond previous;

	void reset() { frame = null; previous = null; }

	Quaterniond sample(Object frame, long revision, Quaterniond current) {
		var turn = previous != null && this.frame == frame && this.revision == revision
			? new Quaterniond(current).conjugate().mul(previous) : new Quaterniond();
		this.frame = frame; this.revision = revision;
		previous = new Quaterniond(current);
		return turn;
	}
}
