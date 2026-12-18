package dev.vanadium.client;

import dev.vanadium.cube.SeamLayout;
import dev.vanadium.seam.SeamInteraction;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;

/** One retained up direction in cube axes, with its own position history for detecting teleports. */
final class FlightReference {
	private final GravityView view = new GravityView(0.35);
	private int lastFace = -1;
	private Vec3 lastPosition = Vec3.ZERO;

	boolean active() { return lastFace >= 0; }
	void clear() { lastFace = -1; }
	Quaternionf frame(float partialTicks) { return view.frame(partialTicks); }

	void tick(SeamLayout layout, int face, Vec3 position, Vec3 velocity, Quaternionf target) {
		if (!active() || teleported(layout, lastFace, face, lastPosition, position, velocity)) view.reset(target);
		else view.tick(target);
		lastFace = face;
		lastPosition = position;
	}

	static boolean teleported(SeamLayout layout, int from, int to, Vec3 previous, Vec3 position, Vec3 velocity) {
		if (from != to) {
			int[] motion = layout.motion(from, to);
			if (motion[4] == -1 && from != SeamLayout.SPACE && to != SeamLayout.SPACE) return true;
			previous = SeamInteraction.move(motion, previous);
		}
		// Large planets need orbital speeds above the eight-block minimum teleport threshold.
		double reach = Math.max(8.0, velocity.length() * 2.0 + 1.0);
		return previous.distanceToSqr(position) > reach * reach;
	}
}
