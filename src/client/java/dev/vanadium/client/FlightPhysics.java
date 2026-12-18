package dev.vanadium.client;

import dev.vanadium.client.render.SeamRenderer;
import dev.vanadium.cube.SeamLayout;
import dev.vanadium.gravity.GravityEntityAccess;
import dev.vanadium.seam.SeamCrossing;
import dev.vanadium.seam.SeamInteraction;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import java.util.function.Consumer;

import static dev.vanadium.client.CubeFlight.fromFrame;
import static dev.vanadium.client.CubeFlight.look;
import static dev.vanadium.client.CubeFlight.pitch;
import static dev.vanadium.client.CubeFlight.yaw;

/** Ground-relative powered controls and the temporary rotation used while vanilla runs travel. */
final class FlightPhysics {
	private final FlightCamera camera;
	/** Powered controls settle independently of the slower screen-leveling reference. */
	private final FlightReference controls = new FlightReference();
	/** True while vanilla moves the player in the air frame, where velocity and look are in that frame. */
	private boolean inFrame;
	private final Quaternionf physicsFrame = new Quaternionf();
	private float worldYRot;
	private float worldXRot;

	FlightPhysics(FlightCamera camera) { this.camera = camera; }

	void clearControls() { controls.clear(); }

	/** A camera-independent control reference, transported in cube axes through every storage handoff. */
	void tickControls(LocalPlayer player, SeamLayout layout, int face) {
		if (face < 0) {
			controls.clear();
			return;
		}
		Quaternionf target = SeamRenderer.motionRotation(layout.rotation(face));
		if (face == SeamLayout.SPACE) {
			target.mul(camera.bodyFrame(player, 1.0F));
		}
		controls.tick(layout, face, player.position(), player.getDeltaMovement(), target);
	}

	/** Powered flight uses ground-relative controls; an elytra uses the physical body frame. */
	Quaternionf frame(Entity entity, float partialTicks) {
		if (!(entity instanceof LocalPlayer player) || !SeamCrossing.flies(player)) {
			return new Quaternionf();
		}
		SeamLayout layout = SeamLayout.of(entity.level());
		int face = layout == null ? -1 : SeamInteraction.regionFace(layout, entity.getX(), entity.getZ());
		if (face >= 0 && player.getAbilities().flying && !player.isFallFlying()) {
			return groundFrame(player, layout, face, partialTicks);
		}
		return camera.bodyFrame(entity, partialTicks);
	}

	/** The retained ground normal also carries an ordinary avatar continuously through a storage handoff. */
	private Quaternionf groundFrame(LocalPlayer player, SeamLayout layout, int face, float partialTicks) {
		return controls.active() && camera.tracks(player, layout)
			? SeamRenderer.motionRotation(layout.rotation(face)).conjugate().mul(controls.frame(partialTicks))
			: face == SeamLayout.SPACE ? camera.bodyFrame(player, partialTicks) : new Quaternionf();
	}

	/**
	 * The avatar settles upright to its supporting face, including ordinary jumps. Its ground reference is retained
	 * in cube axes, so a handoff does not instantly turn the skin by ninety degrees. Only that short transition
	 * tilts a grounded avatar; the separately smoothed eye reference cannot leave its feet floating on a flat face.
	 * Elytra uses its free-flight reference. Turned models retain the collision center as their pivot.
	 */
	Quaternionf modelFrame(LocalPlayer player, float partialTicks) {
		SeamLayout layout = SeamLayout.of(player.level());
		int face = layout == null ? -1 : SeamInteraction.regionFace(layout, player.getX(), player.getZ());
		if (face < 0) {
			return new Quaternionf();
		}
		if (player.isFallFlying()) {
			return camera.bodyFrame(player, partialTicks);
		}
		return groundFrame(player, layout, face, partialTicks);
	}

	/**
	 * Starts vanilla flight physics in its control frame: velocity and look turn into that frame. An identity frame
	 * still enters, so ordinary airborne steering cannot mistake ground-aligned creative flight for a fall.
	 */
	boolean enterFrame(LocalPlayer player) {
		Quaternionf frame = frame(player, 1.0F);
		if (!SeamCrossing.flies(player) || SeamLayout.of(player.level()) == null) {
			return false;
		}
		physicsFrame.set(frame);
		worldYRot = player.getYRot();
		worldXRot = player.getXRot();
		camera.syncScreenUp(player, camera.screenFrame(player, 1.0F));
		Quaternionf toAir = new Quaternionf(frame).conjugate();
		Vector3f look = look(worldYRot, worldXRot);
		Vector3f localLook = toAir.transform(new Vector3f(look));
		// Elytra aerodynamics needs the actual look, with yaw and pitch taken from the same transformed vector.
		// The leveled screen's heading differs from that look's projection near an oblique cube edge. Powered
		// movement, and a glide looking exactly along flight up, still use the screen's stable heading.
		Vector3f heading = player.isFallFlying() && localLook.x * localLook.x + localLook.z * localLook.z > 1.0E-10F
			? localLook : toAir.transform(camera.heading(look, frame));
		player.setDeltaMovement(fromFrame(toAir, player.getDeltaMovement()));
		player.setYRot(yaw(heading, worldYRot));
		player.setXRot(pitch(localLook));
		((GravityEntityAccess) player).vanadium$setPhysicsFrame(physicsFrame);
		inFrame = true;
		return true;
	}

	/** Ends flight physics in the air frame: the velocity turns back, and the look is the one from before. */
	void leaveFrame(LocalPlayer player) {
		inFrame = false;
		((GravityEntityAccess) player).vanadium$setPhysicsFrame(null);
		player.setDeltaMovement(fromFrame(physicsFrame, player.getDeltaMovement()));
		player.setYRot(worldYRot);
		player.setXRot(worldXRot);
	}

	boolean inFrame() {
		return inFrame;
	}

	/**
	 * Runs a move of vanilla, which collides with blocks in the face frame, from inside the air frame: the move and the
	 * velocity turn into the face frame for it and back after.
	 */
	void moveInFaceFrame(LocalPlayer player, Vec3 delta, Consumer<Vec3> move) {
		float yRot = player.getYRot();
		float xRot = player.getXRot();
		leaveFrame(player);
		try {
			move.accept(fromFrame(physicsFrame, delta));
		} finally {
			player.setDeltaMovement(fromFrame(new Quaternionf(physicsFrame).conjugate(), player.getDeltaMovement()));
			player.setYRot(yRot);
			player.setXRot(xRot);
			((GravityEntityAccess) player).vanadium$setPhysicsFrame(physicsFrame);
			inFrame = true;
		}
	}

}
