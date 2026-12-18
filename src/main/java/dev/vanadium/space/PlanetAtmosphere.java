package dev.vanadium.space;

/** Planet-local heights in blocks. Weather and the optically thin upper air have independent envelopes. */
public final class PlanetAtmosphere {
	private PlanetAtmosphere() {}

	public static float weatherHeight(int radius) {
		return Math.clamp(radius * 0.75F, 256, 512);
	}

	public static float height(int radius) {
		return 2 * weatherHeight(radius);
	}

	/** Encloses the rounded atmosphere and the existing gameplay air/face-storage transition on every face. */
	public static double travelEnvelope(int radius, int rounding) {
		double air = Math.sqrt(3) * (radius - rounding) + rounding + height(radius);
		double gameplayAir = Math.sqrt(3) * (radius + 256.0) + 20 + 120;
		return Math.max(air, gameplayAir);
	}
}
