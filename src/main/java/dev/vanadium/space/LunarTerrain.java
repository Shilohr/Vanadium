package dev.vanadium.space;

import dev.vanadium.cube.CubePlanetMath;
import net.minecraft.world.phys.Vec3;

/** The same continuous, seeded lunar surface is sampled by chunks and by the distant mesh. */
public final class LunarTerrain {
	private LunarTerrain() {}
	private record Crater(Vec3 center, double width) {}
	private static final java.util.Map<CelestialSystem, Crater[]> CRATERS = java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

	private static Crater[] craters(CelestialSystem system) {
		return CRATERS.computeIfAbsent(system, s -> {
			Crater[] result = new Crater[64];
			long seed = s.seed ^ 0x6a09e667f3bcc909L;
			for (int i = 0; i < result.length; i++) {
				seed = mix(seed + i);
				double y = unit(seed) * 2 - 1;
				double a = unit(mix(seed)) * Math.PI * 2;
				double r = Math.sqrt(1 - y * y);
				result[i] = new Crater(new Vec3(r * Math.cos(a), y, r * Math.sin(a)), 0.035 + 0.16 * unit(mix(seed + 1)));
			}
			return result;
		});
	}

	public static double height(CelestialSystem system, Vec3 direction) {
		Vec3 n = direction.normalize();
		double scale = Math.min(12, system.moonRadius * 0.06);
		double h = scale * 0.2 * (Math.sin(n.x * 29 + (system.seed & 255))
			* Math.cos(n.y * 23) + Math.sin(n.z * 31 + n.x * 11));
		for (Crater crater : craters(system)) {
			double d = n.distanceTo(crater.center) / crater.width;
			if (d < 1.4) {
				double bowl = Math.max(0, 1 - d * d);
				double rim = Math.exp(-Math.pow((d - 1) * 7, 2)) * 0.25;
				h += scale * (rim - bowl * 0.7);
			}
		}
		return h;
	}

	public static Vec3 surface(CelestialSystem system, Vec3 point) {
		double[] out = new double[3];
		CubePlanetMath.roundedCubeSurfacePoint(point.x, point.y, point.z,
			system.moonRadius, system.moonRounding, out);
		Vec3 base = new Vec3(out[0], out[1], out[2]);
		Vec3 direction = base.normalize();
		double terrain = height(system, direction);
		double low = 0, high = system.moonRadius * Math.sqrt(3) + 32;
		for (int i = 0; i < 32; i++) {
			double r = (low + high) * 0.5;
			double d = CubePlanetMath.roundedCubeDistance(direction.x * r, direction.y * r, direction.z * r,
				system.moonRadius, system.moonRounding) - terrain;
			if (d > 0) high = r;
			else low = r;
		}
		return direction.scale((low + high) * 0.5);
	}

	public static double density(CelestialSystem system, Vec3 point) {
		return CubePlanetMath.roundedCubeDistance(point.x, point.y, point.z, system.moonRadius, system.moonRounding)
			- height(system, point);
	}

	private static long mix(long x) {
		x = (x ^ x >>> 30) * 0xbf58476d1ce4e5b9L;
		x = (x ^ x >>> 27) * 0x94d049bb133111ebL;
		return x ^ x >>> 31;
	}

	private static double unit(long x) {
		return (x >>> 11) * 0x1.0p-53;
	}
}
