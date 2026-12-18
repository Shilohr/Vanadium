package dev.vanadium.gravity;

import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.jspecify.annotations.Nullable;

public interface GravityEntityAccess {
	/**
	 * The reference pull in units of normal player gravity, or null outside a cube level.
	 * Forces use GravityMotion.acceleration so entity-specific vanilla constants apply only near the surface.
	 */
	@Nullable Vec3 vanadium$edgePull();

	/** The rotation into storage axes while flight temporarily simulates velocity in its local gravity frame. */
	@Nullable Quaternionf vanadium$physicsFrame();

	void vanadium$setPhysicsFrame(@Nullable Quaternionf frame);

	/** Last meaningful down in cube axes, retained at an actual zero of the field. */
	@Nullable Vec3 vanadium$lastDown();

	void vanadium$setLastDown(Vec3 down);

	/** The face that the entity left for space, or -1. A Steadfast lock in space keeps the down of that face. */
	int vanadium$spaceFace();

	void vanadium$setSpaceFace(int face);
}
