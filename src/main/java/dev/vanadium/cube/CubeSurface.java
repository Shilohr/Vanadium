package dev.vanadium.cube;

import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/** The rounded terrain's orientation, used by lighting, rails and the reduced-tilt accessibility view. */
public final class CubeSurface {
	private CubeSurface() {}

	/** Down along a rounded box normal, or null on its flat top. This is a surface normal, not a gravitational field. */
	public static @Nullable Vec3 down(SeamLayout layout, double x, double y, double z, double radius) {
		int bx = Mth.floor(x);
		if (!layout.inRegion(bx, Mth.floor(z))) {
			return null;
		}
		double cx = x - layout.offsetX(layout.faceIndexAt(bx)) - 0.5;
		double cy = y - layout.centerY - 0.5;
		double cz = z - 0.5;
		double core = levelCore(Math.abs(cx), Math.abs(cy), Math.abs(cz), radius);
		double dx = cx - Math.clamp(cx, -core, core);
		double dy = cy - Math.clamp(cy, -core, core);
		double dz = cz - Math.clamp(cz, -core, core);
		if (dy > 0.0 && dx * dx + dz * dz < 1.0E-6 * dy * dy) {
			return null;
		}
		double nx = dx * Math.sqrt(Math.abs(dx));
		double ny = dy * Math.sqrt(Math.abs(dy));
		double nz = dz * Math.sqrt(Math.abs(dz));
		double length = Math.sqrt(nx * nx + ny * ny + nz * nz);
		return length < 1.0E-12 ? null : new Vec3(-nx / length, -ny / length, -nz / length);
	}

	/** The offset surface uses a power-2.5 rounding, retaining the existing smooth terrain shading at a seam. */
	private static double levelCore(double ax, double ay, double az, double radius) {
		double max = Math.max(ax, Math.max(ay, az));
		if (radius <= 0.0) {
			return max - 1.0E-6;
		}
		double mid = Math.max(Math.min(ax, ay), Math.min(Math.max(ax, ay), az));
		if (mid <= max - radius) {
			return max - radius;
		}
		double power = power(radius);
		if (power(ax) + power(ay) + power(az) <= power) {
			return 0.0;
		}
		double low = Math.max(0.0, max - radius);
		double high = max;
		for (int i = 0; i < 40; i++) {
			double half = (low + high) * 0.5;
			double distance = power(Math.max(ax - half, 0.0)) + power(Math.max(ay - half, 0.0)) + power(Math.max(az - half, 0.0));
			if (distance > power) {
				low = half;
			} else {
				high = half;
			}
		}
		return (low + high) * 0.5;
	}

	private static double power(double value) {
		return value * value * Math.sqrt(value);
	}
}
