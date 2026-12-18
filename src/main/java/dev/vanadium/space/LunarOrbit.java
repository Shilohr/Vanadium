package dev.vanadium.space;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

/** Persisted physical lunar dimensions and a gameplay-prescribed center-to-center orbit. */
public record LunarOrbit(int radius, int rounding, double distance) {
	public static final Codec<LunarOrbit> CODEC = RecordCodecBuilder.create(i -> i.group(
		Codec.intRange(3, 500000).fieldOf("radius").forGetter(LunarOrbit::radius),
		Codec.intRange(2, 499999).fieldOf("rounding").forGetter(LunarOrbit::rounding),
		Codec.doubleRange(1, 8000000).fieldOf("distance").forGetter(LunarOrbit::distance)
	).apply(i, LunarOrbit::new));
	// The bright 8/32-wide region of vanilla's 40-wide moon quad, at distance 100.
	public static final double APPARENT_DIAMETER = 2 * Math.atan(0.05);
	public static final double EXIT_HYSTERESIS = 1.1;
	public static final double TRAVEL_GAP = 64;

	public LunarOrbit {
		if (radius < 3 || rounding < 2 || rounding >= radius || !Double.isFinite(distance) || distance <= radius)
			throw new IllegalArgumentException("Invalid lunar dimensions or distance");
	}

	/** New moons may grow to leave room for the planetary air and both travel transitions. */
	public static LunarOrbit fit(int planetRadius, int planetRounding) {
		validatePlanet(planetRadius, planetRounding);
		int radius = legacyRadius(planetRadius);
		while (true) {
			LunarOrbit orbit = forRadius(planetRadius, planetRounding, radius);
			// Whole blocks and a conservative all-orientations clearance can make the baseline slightly smaller.
			if (orbit.apparentDiameter(planetRadius) >= APPARENT_DIAMETER * 0.98) return orbit;
			radius++;
		}
	}

	/** Old saves retain their exact terrain layout. Only the orbit is fitted during metadata migration. */
	public static LunarOrbit legacy(int planetRadius, int planetRounding) {
		validatePlanet(planetRadius, planetRounding);
		return forRadius(planetRadius, planetRounding, legacyRadius(planetRadius));
	}

	private static void validatePlanet(int radius, int rounding) {
		if (radius < 15 || radius > 500000 || rounding < 2 || rounding >= radius)
			throw new IllegalArgumentException("Invalid planetary dimensions");
	}

	private static int legacyRadius(int planetRadius) {
		return Math.max(3, (int) Math.round(planetRadius * CelestialSystem.MOON_RATIO));
	}

	private static LunarOrbit forRadius(int planetRadius, int planetRounding, int radius) {
		int rounding = Math.min(radius - 1, Math.max(2, (int) Math.round(planetRounding * radius / (double) planetRadius)));
		double halfAngle = APPARENT_DIAMETER * 0.5;
		double core = radius - rounding;
		// Tangent to the rounded near-face diagonal, viewed from the planetary datum directly below the moon.
		double desired = planetRadius + core + Math.sqrt(2) * core / Math.tan(halfAngle) + rounding / Math.sin(halfAngle);
		return new LunarOrbit(radius, rounding, Math.max(desired, minimumDistance(planetRadius, planetRounding, radius)));
	}

	public double apparentDiameter(int planetRadius) {
		double side = Math.sqrt(2) * (radius - rounding);
		double forward = distance - planetRadius - (radius - rounding);
		return 2 * (Math.atan2(side, forward) + Math.asin(Math.min(1, rounding / Math.hypot(side, forward))));
	}

	public static double transferRadius(int moonRadius) {
		// Both body frames must already use their central field, including at a cube corner.
		return Math.sqrt(3) * (moonRadius + 256.0 + dev.vanadium.cube.CubeGravity.SPACE_BLEND_HEIGHT) + 8;
	}

	public static double minimumDistance(int planetRadius, int planetRounding, int moonRadius) {
		return PlanetAtmosphere.travelEnvelope(planetRadius, planetRounding)
			+ EXIT_HYSTERESIS * transferRadius(moonRadius) + TRAVEL_GAP;
	}
}
