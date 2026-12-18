package dev.vanadium.space.simulation;

import java.util.List;

/** Immutable transaction receipt. Source snapshots also define inherited terrain in the output frames. */
public record ImpactEvent(long sequence, double ticks, Outcome outcome, List<OrbitalBody> sources,
		List<OrbitalBody> remnants, double dissipatedEnergy) {
	public enum Outcome { MERGER, PARTIAL_ACCRETION, HIT_AND_RUN, DISRUPTION, TIDAL_DISRUPTION, SPIN_DISRUPTION }
	public boolean keepsTerrain() {
		return sources.stream().map(OrbitalBody::id).toList().equals(remnants.stream().map(OrbitalBody::id).toList());
	}

	public ImpactEvent {
		sources = sources.stream().map(OrbitalBody::copy).toList();
		remnants = remnants.stream().map(OrbitalBody::copy).toList();
	}
}
