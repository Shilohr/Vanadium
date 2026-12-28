package dev.vanadium.cube;

import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/** Vanilla surface gravity blending into a size-calibrated, central field above the build height. */
public final class CubeGravity {
	/** Retained experimental uniform-cube model. Enable in a shared client/server build to restore its old field. */
	public static final boolean CUBE_FIELD_ENABLED = false;
	public static final double SPACE_BLEND_HEIGHT = 64.0;
	private final SeamLayout layout;
	public SpaceGravity space;

	CubeGravity(SeamLayout layout) {
		this.layout = layout;
		configure();
	}

	public void configure() {
		this.space = new SpaceGravity(layout.radius, SpaceGravity.REFERENCE_GRAVITY * layout.gravityScale);
	}

	/** Blocks between the box corners of the storage top and the exosphere, so the sphere holds the whole box. */
	private static final double EXOSPHERE_CORNER_GAP = 20.0;
	/** Gameplay atmosphere tapers to vacuum over this distance; gravity is independent of air density. */
	private static final double EXOSPHERE_FADE = 120.0;
	/**
	 * Reference acceleration in units of normal player gravity. Entity physics uses {@link #forceAt} to keep
	 * vanilla surface constants while applying the same absolute acceleration to every ordinary body in space.
	 */
	public @Nullable Vec3 accelerationAt(double x, double y, double z) {
		Vec3 force = this.forceAt(x, y, z, SpaceGravity.REFERENCE_GRAVITY);
		return force == null ? null : force.scale(1.0 / SpaceGravity.REFERENCE_GRAVITY);
	}

	/** Absolute acceleration in storage axes. The transition depends on position, never the storage handoff. */
	public @Nullable Vec3 forceAt(double x, double y, double z, double surfaceGravity) {
		int region = this.layout.regionAt(Mth.floor(x), Mth.floor(z));
		if (region < 0) {
			return null;
		}
		return forceAt(region, this.layout.cubeOffset(region, x, y, z), surfaceGravity);
	}

	public Vec3 forceAt(int region, Vec3 p, double surfaceGravity) {
		surfaceGravity *= this.layout.gravityScale;
		if (CUBE_FIELD_ENABLED) {
			double strength = this.cubeField(p).length() * surfaceGravity;
			return region == SeamLayout.SPACE
				? this.layout.faceDown(SeamLayout.dominantFace(p.x, p.y, p.z)).scale(strength)
				: new Vec3(0.0, -strength, 0.0);
		}
		double blend = this.spaceWeight(p.x, p.y, p.z);
		if (region != SeamLayout.SPACE && blend == 0.0) {
			return new Vec3(0.0, -surfaceGravity, 0.0);
		}
		Vec3 ground = this.layout.faceDown(SeamLayout.dominantFace(p.x, p.y, p.z)).scale(surfaceGravity);
		Vec3 force = blend == 0.0 ? ground : ground.lerp(this.space.acceleration(p), blend);
		return this.toStorage(region, force);
	}

	/** Lightweight orientation target. The client retains and smooths it in cube coordinates through face changes. */
	public @Nullable Vec3 fieldAt(double x, double y, double z) {
		int region = this.layout.regionAt(Mth.floor(x), Mth.floor(z));
		return region < 0 ? null : fieldAt(region, layout.cubeOffset(region, x, y, z));
	}

	public Vec3 fieldAt(int region, Vec3 local) {
		return CUBE_FIELD_ENABLED ? toStorage(region, cubeField(local)) : forceAt(region, local, SpaceGravity.REFERENCE_GRAVITY)
			.scale(1 / SpaceGravity.REFERENCE_GRAVITY);
	}

	private Vec3 toStorage(int region, Vec3 pull) {
		int[] m = this.layout.rotation(region);
		return new Vec3(
			m[0] * pull.x + m[3] * pull.y + m[6] * pull.z,
			m[1] * pull.x + m[4] * pull.y + m[7] * pull.z,
			m[2] * pull.x + m[5] * pull.y + m[8] * pull.z
		);
	}

	/** The radius of the exosphere: the sphere around the box of the storage top, {@link #EXOSPHERE_CORNER_GAP} past its corners. */
	public double exosphereRadius() {
		return Math.sqrt(3.0) * this.layout.stratosphereTop() + EXOSPHERE_CORNER_GAP;
	}

	/** Reference acceleration in cube axes, in units of normal player gravity. */
	public Vec3 inCube(double cx, double cy, double cz) {
		Vec3 position = new Vec3(cx, cy, cz);
		if (CUBE_FIELD_ENABLED) {
			return this.cubeField(position);
		}
		Vec3 ground = this.layout.faceDown(SeamLayout.dominantFace(cx, cy, cz)).scale(this.layout.gravityScale);
		double blend = this.spaceWeight(cx, cy, cz);
		return blend == 0.0 ? ground : ground.lerp(this.space.acceleration(position).scale(1.0 / SpaceGravity.REFERENCE_GRAVITY), blend);
	}

	/** Preserved analytic implementation; the default model never calls the cube solver, including for orientation. */
	private Vec3 cubeField(Vec3 position) {
		double radius = this.layout.radius;
		CuboidGravity.Pull pull = CuboidGravity.sample(position.x / radius, position.y / radius, position.z / radius);
		return new Vec3(pull.x(), pull.y(), pull.z());
	}

	/** The 64 blocks above the build-height cube smoothly release the supporting face in favor of central gravity. */
	public double spaceWeight(double cx, double cy, double cz) {
		if (!this.layout.hasSpace()) {
			return 0.0;
		}
		double level = Math.max(Math.abs(cx), Math.max(Math.abs(cy), Math.abs(cz)));
		double t = Math.clamp((level - this.layout.stratosphereTop()) / SPACE_BLEND_HEIGHT, 0.0, 1.0);
		return t * t * (3.0 - 2.0 * t);
	}

	/** A smooth gameplay air-density proxy in cube axes, identical on either side of a storage handoff. */
	public double airDensity(double cx, double cy, double cz) {
		if (!this.layout.atmosphere) return 0.0;
		double distance = Math.sqrt(cx * cx + cy * cy + cz * cz);
		double t = this.layout.hasSpace() ? Math.clamp((distance - this.exosphereRadius()) / EXOSPHERE_FADE, 0.0, 1.0) : 0.0;
		return 1.0 - t * t * (3.0 - 2.0 * t);
	}

	/** Unit down target; camera smoothing is independent of movement's instantaneous acceleration. */
	public @Nullable Vec3 directionAt(double x, double y, double z) {
		Vec3 pull = this.fieldAt(x, y, z);
		return pull == null || pull.lengthSqr() == 0.0 ? null : pull.scale(1.0 / pull.length());
	}
}
