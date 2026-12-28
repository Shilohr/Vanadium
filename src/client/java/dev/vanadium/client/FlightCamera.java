package dev.vanadium.client;

import dev.vanadium.client.compat.BarrelRoll;
import dev.vanadium.client.render.SeamRenderer;
import dev.vanadium.cube.SeamLayout;
import dev.vanadium.cube.CubeSurface;
import dev.vanadium.gravity.GravityLock;
import dev.vanadium.gravity.GravityMotion;
import dev.vanadium.seam.SeamInteraction;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Quaterniond;
import org.joml.Vector3f;

import static dev.vanadium.client.CubeFlight.faceScreenUp;
import static dev.vanadium.client.CubeFlight.isIdentity;
import static dev.vanadium.client.CubeFlight.look;
import static dev.vanadium.client.CubeFlight.pitch;
import static dev.vanadium.client.CubeFlight.turnLook;
import static dev.vanadium.client.CubeFlight.viewLook;
import static dev.vanadium.client.CubeFlight.yaw;

/** Retained look, eye and interpolation history of the local player. Only the client thread advances it. */
final class FlightCamera {
	private static final float EASE_TICKS = 8.0F;
	/** The radius of the view turn over an edge with the Edge Camera Tilt option off. */
	private static final double TILT_OFF_RADIUS = 2.0;
	/** The pitch in the air frame stays this far from straight up or down, where it gives no yaw. */
	private static final float MAX_PITCH = 89.9F;
	private final GravityView gaze = new GravityView();
	/** Level the screen with its supporting face. A slower response softens oblique, ninety-degree handoffs. */
	private final GravityView surface = new GravityView(0.18);
	/** Eyes and gliding use their own retained up, independently of free gaze and the screen's roll limiter. */
	private final FlightReference eyes = new FlightReference();
	private LocalPlayer viewPlayer;
	private SeamLayout viewLayout;
	private boolean hasGaze;

	private float weight;
	private float weightO;
	/** Creative flight's blend, used by the reduced-tilt option to release its ground-height smoothing. */
	private float wideWeight;
	private float wideWeightO;
	/** How far a Steadfast lock holds the frame, and the last frame it held, so the frame eases when the lock begins or ends. */
	private float lockWeight;
	private float lockWeightO;
	private final Quaternionf lastLocked = new Quaternionf();
	private boolean hasLastLocked;
	/**
	 * The view frame of the local player in the space region, carried from tick to tick by the shortest turn of its up.
	 * Space is stored in the frame of the UP face, and a frame made from that up alone spun about its up directly
	 * under the DOWN face, where the turn to the up is half a turn about no clear axis.
	 */
	private final Quaternionf spaceFrame = new Quaternionf();
	private boolean hasSpaceFrame;
	/**
	 * The view frame of flight in the space region and of space past the exosphere. It does not follow the pull:
	 * the look turns about its up, as on the ground, and a look past straight up or down turns the frame over with it,
	 * so the view can loop with no roll.
	 */
	private final Quaternionf freeFrame = new Quaternionf();
	final CelestialFrameHistory celestialFrame = new CelestialFrameHistory();
	private boolean carriedRoll;
	record BodyTransfer(String body, Quaternionf frame, Vector3f up, Vector3f look, Vec3 position, Vec3 velocity) {}
	private BodyTransfer bodyTransfer;
	/** Whether the view is independent of gravity. Physics continues in its separate ground-relative frame. */
	private boolean free;
	private int freeRegion = -1;
	private final Quaternionf lastView = new Quaternionf();
	private static final double FREE_RETURN_GAP = 8.0;
	/** Hold the chosen look through free-flight leveling and a short settling tail. */
	private int freeReturnTicks;
	private static final int FREE_RETURN_TICKS = 20;

	/** Release the old player and level on disconnect; the next tick initializes a fresh view. */
	void reset() {
		celestialFrame.reset();
		bodyTransfer = null;
		viewPlayer = null;
		viewLayout = null;
		hasGaze = false;
		eyes.clear();
		free = false;
		freeRegion = -1;
		freeReturnTicks = 0;
	}

	void prepareBodyTransfer(dev.vanadium.network.CubeNetworking.BodyTransferPayload payload) {
		LocalPlayer player = net.minecraft.client.Minecraft.getInstance().player;
		if (player == null) return;
		SeamLayout layout = SeamLayout.of(player.level());
		var system = dev.vanadium.space.CelestialWorld.of(player.level());
		if (layout == null || system == null || layout.nether || layout.body.id().equals(payload.body())) return;
		var target = dev.vanadium.space.CelestialSystem.Body.of(payload.body());
		Quaternionf q = new Quaternionf(system.rotation(target, payload.ticks()).conjugate()
			.mul(system.rotation(dev.vanadium.space.CelestialWorld.body(layout), payload.ticks())));
		bodyTransfer = new BodyTransfer(payload.body(), q.mul(screenFrame(player, 1), new Quaternionf()),
			q.transform(new Vector3f(screenUp)), q.transform(look(player.getYRot(), player.getXRot())), payload.position(), payload.velocity());
	}

	BodyTransfer takeTransfer(SeamLayout layout) {
		BodyTransfer pending = bodyTransfer;
		bodyTransfer = null;
		return pending != null && layout != null && layout.body.id().equals(pending.body()) ? pending : null;
	}

	void resume(LocalPlayer player, SeamLayout layout, BodyTransfer pending) {
		viewPlayer = player;
		viewLayout = layout;
		player.setPos(pending.position());
		player.setDeltaMovement(pending.velocity());
		player.setYRot(yaw(pending.look(), player.getYRot()));
		player.setXRot(pitch(pending.look()));
		player.setOldPosAndRot();
		free = true;
		freeRegion = lastUpFace = viewFace = SeamLayout.SPACE;
		freeFrame.set(pending.frame());
		lastView.set(pending.frame());
		lastPosition = player.position();
		screenUp.set(pending.up());
		screenUpO.set(pending.up());
		syncedLook.set(pending.look());
		lastUp.set(pending.frame().transform(new Vector3f(0, 1, 0)));
	}

	/**
	 * Where the view frame of the player is taken, as an offset from the player. The turn over an edge depends on the
	 * height, so a step of a stair or a slab tilted the view by a few degrees in one tick, and a jump bobbed it. On foot
	 * the point eases after the ground, and a jump does not raise it. In a vehicle it is at the player. A glide eases it
	 * to the player, and creative flight holds it until the view has blended into the flight frame (see freeViewFrame).
	 */
	private Vec3 viewOffset = Vec3.ZERO;
	private Vec3 viewOffsetO = Vec3.ZERO;
	private double groundY;
	private int viewFace = -1;
	private static final double VIEW_EASE = 0.35;
	/**
	 * The most the eased point trails the target. A fall then moves the view at the speed of the fall, a block behind,
	 * where a snap at a larger gap tilted the view by up to 20 degrees in one tick.
	 */
	private static final double VIEW_MAX_LAG = 1.0;

	private void tickViewY(LocalPlayer player, boolean flies, SeamLayout layout, int face) {
		double y = player.getY();
		viewOffsetO = viewOffset;
		if (face != viewFace && face >= 0 && viewFace >= 0) {
			// The up of the old face is sideways in the new one. Kept as a height in the new face, a lag of half a block
			// moved the view 4 to 7 degrees at the crossing.
			int[] m = layout.motion(viewFace, face);
			viewOffset = SeamInteraction.rotate(m, viewOffset);
			viewOffsetO = SeamInteraction.rotate(m, viewOffsetO);
			// A fall over the edge moves up in the frame of the new face. Held as a jump from the crossing, the view
			// fell a third of a block behind and the turn slowed to half for two ticks. Until the next landing there is
			// no ground to hold to.
			groundY = Double.POSITIVE_INFINITY;
		}
		if (player.onGround()) {
			groundY = y;
		}
		// Held at the ground of the take-off, a flight that ends high up would blend the view back in from a point far below.
		boolean flown = flies && wideWeightO >= 1.0F;
		if (player.isPassenger() || face < 0 || viewFace < 0 || flown) {
			viewOffset = Vec3.ZERO;
			viewOffsetO = Vec3.ZERO;
			groundY = y;
		} else if (player.isFallFlying()) {
			// A glide starts in the air, where the point was held at the ground. Set to the player at once, it moved up
			// to a block in one tick and the tilt jumped.
			viewOffset = viewOffset.scale(1.0 - VIEW_EASE);
			groundY = y;
		} else {
			Vec3 target = new Vec3(0.0, player.onGround() ? 0.0 : Math.min(0.0, groundY - y), 0.0);
			// The point stays at its height as the player moves up or down, then eases after the target. Eased as an
			// offset alone, it rose with the player: about 0.4 blocks in a jump, and a full step on stairs.
			Vec3 held = viewOffset.subtract(0.0, y - player.yo, 0.0);
			Vec3 lag = held.add(target.subtract(held).scale(VIEW_EASE)).subtract(target);
			viewOffset = target.add(lag.length() > VIEW_MAX_LAG ? lag.scale(VIEW_MAX_LAG / lag.length()) : lag);
		}
		viewFace = face;
	}

	boolean tracks(LocalPlayer player, SeamLayout layout) {
		return player == viewPlayer && layout == viewLayout;
	}

	void bind(LocalPlayer player, SeamLayout layout) {
		celestialFrame.reset();
		viewPlayer = player;
		viewLayout = layout;
		hasGaze = false;
		eyes.clear();
		hasSpaceFrame = false;
		hasLastLocked = false;
		free = false;
		freeRegion = -1;
		freeReturnTicks = 0;
		lastView.identity();
		weight = wideWeight = lockWeight = 0.0F;
		lastUpFace = viewFace = -1;
		screenUpState = ScreenUp.NONE;
		glideRoll = glideRollO = 0.0F;
	}

	void blend(LocalPlayer player, SeamLayout layout, boolean wide, boolean held, boolean flies) {
		weightO = weight;
		wideWeightO = wideWeight;
		lockWeightO = lockWeight;
		// The free view hides the reduced-tilt blend. Settle it there instead of carrying a delayed tilt on return.
		wideWeight = free ? (wide ? 1.0F : 0.0F) : Math.clamp(wideWeight + (wide ? 1.0F : -1.0F) / EASE_TICKS, 0.0F, 1.0F);
		lockWeight = Math.clamp(lockWeight + (held ? 1.0F : -1.0F) / EASE_TICKS, 0.0F, 1.0F);
		if (held) {
			lastLocked.set(lockedFrame(layout, player));
			hasLastLocked = true;
		}
		weight = Math.clamp(weight + (flies ? 1.0F : -1.0F) / EASE_TICKS, 0.0F, 1.0F);
	}

	void finishTick(LocalPlayer player, SeamLayout layout, int face, boolean wide, boolean held, boolean flies) {
		tickFreeFrame(player, layout, face, wide, held);
		tickViewY(player, flies, layout, face);
		tickGaze(player, layout, face);
		carryLook(player, layout, face);
		carriedRoll = false;
		lastView.set(screenFrame(player, 1.0F));
		freeReturnTicks = Math.max(0, freeReturnTicks - 1);
	}

	boolean free() { return free; }

	void carryBodyRotation(LocalPlayer player, SeamLayout layout, Quaterniond turn) {
		if (lastUpFace >= 0 && teleported(layout, lastUpFace, SeamLayout.SPACE, player.position())) return;
		Quaternionf q = new Quaternionf(turn);
		freeFrame.premul(q).normalize();
		lastView.premul(q).normalize();
		// Like the look, roll must interpolate from the previous tick, not start
		// each frame with the entire next tick's rotation already applied.
		screenUpO.set(screenUp);
		carriedRoll = true;
		q.transform(screenUp);
		q.transform(syncedLook);
		Vector3f look = q.transform(look(player.getYRot(), player.getXRot()));
		player.setYRot(yaw(look, player.getYRot()));
		player.setXRot(pitch(look));
	}

	/** The up of the view frame at the end of the last tick, in the face frame, and the face region it was in. */
	private final Vector3f lastUp = new Vector3f(0.0F, 1.0F, 0.0F);
	private int lastUpFace = -1;

	/** The cosine of the largest turn of the up at a crossing that the look turns with: 30 degrees. */
	private static final float SEAM_CARRY_MIN_COS = 0.866F;

	/** The roll of the screen about the look that eases out after a glide tilted the view frame, in radians. */
	private float glideRoll;
	private float glideRollO;
	private static final float GLIDE_ROLL_KEEP = 0.9F;

	private Vec3 lastPosition = Vec3.ZERO;

	/** A coordinate handoff never enters the spring: both its orientation and angular velocity live in cube axes. */
	private void tickGaze(LocalPlayer player, SeamLayout layout, int face) {
		if (face < 0 || BarrelRoll.rolling(player)) {
			hasGaze = false;
			return;
		}
		if (free) {
			// Retain the exact free orientation in cube axes. Leaving space then starts both springs from the view
			// already on screen, including when the same tick transports the player onto a face.
			retainFreeView(player, layout, face);
			return;
		}
		Quaternionf target = SeamRenderer.motionRotation(layout.rotation(face)).mul(targetViewFrame(player, 1.0F));
		Quaternionf ground = face == SeamLayout.SPACE ? target : SeamRenderer.motionRotation(layout.rotation(face));
		if (!hasGaze || lastUpFace < 0 || teleported(layout, lastUpFace, face, player.position())) {
			gaze.reset(target);
			surface.reset(ground);
			screenUpState = ScreenUp.NONE;
			lastUpFace = -1;
		} else {
			gaze.tick(target);
			surface.tick(ground);
			if (freeReturnTicks > 0 && surface.frame(1).transform(new Vector3f(0, 1, 0))
				.distanceSquared(ground.transform(new Vector3f(0, 1, 0))) > 1.0E-6F) {
				freeReturnTicks = FREE_RETURN_TICKS;
			}
		}
		hasGaze = true;
	}

	/** Whether the player is farther from where the last tick put it, carried over a face change, than a step can reach. */
	private boolean teleported(SeamLayout layout, int lastFace, int face, Vec3 position) {
		return FlightReference.teleported(layout, lastFace, face, lastPosition, position,
			viewPlayer == null ? Vec3.ZERO : viewPlayer.getDeltaMovement());
	}

	void tickEyes(LocalPlayer player, SeamLayout layout, int face) {
		if (face < 0) {
			eyes.clear();
			return;
		}
		Vec3 down = GravityMotion.down(player, player.getBoundingBox().getCenter());
		Quaternionf target = SeamRenderer.motionRotation(layout.rotation(face)).mul(
			new Quaternionf().rotationTo(0, 1, 0, (float) -down.x, (float) -down.y, (float) -down.z));
		eyes.tick(layout, face, player.position(), player.getDeltaMovement(), target);
	}

	/** Carries only the forward incline and levels sideways against the supporting face. */
	private void carryLook(LocalPlayer player, SeamLayout layout, int face) {
		glideRollO = glideRoll;
		glideRoll *= GLIDE_ROLL_KEEP;
		Quaternionf view = viewFrame(player, 1.0F);
		Quaternionf level = screenFrame(player, 1.0F);
		Vector3f up = view.transform(new Vector3f(0.0F, 1.0F, 0.0F));
		Vector3f last = new Vector3f(lastUp);
		int lastFace = lastUpFace;
		lastUp.set(up);
		lastUpFace = face;
		if (CubeFlight.inFrame() || face < 0) {
			return;
		}
		if (BarrelRoll.rolling(player)) {
			// The roll of the mod holds the screen up. When it stops, the screen up starts again from the yaw.
			screenUpState = ScreenUp.NONE;
			glideRoll = 0.0F;
			glideRollO = 0.0F;
			return;
		}
		boolean tiltEnds = screenUpState == ScreenUp.TILTED && isIdentity(view);
		// A world that was just joined or a teleport keeps no screen up from before: it would stay in the frame of the old
		// place, tilted wrong, until the look changed.
		Vec3 position = player.position();
		boolean placed = lastFace < 0 || teleported(layout, lastFace, face, position);
		lastPosition = position;
		if (placed) {
			screenUpState = ScreenUp.NONE;
		}
		syncScreenUp(player, level);
		if (placed) {
			upright(screenUp, syncedLook, level);
			lastUp.set(up);
		}
		if (!carriedRoll || !free || placed) screenUpO.set(screenUp);
		if (free) {
			// In free space the transported screen up is authoritative. Reprojecting a normal almost parallel
			// to the look amplifies rounding error at every tick and slowly rolls repeated pitch-only turns.
			screenUp.fma(-screenUp.dot(syncedLook), syncedLook).normalize();
			return;
		}
		upright(screenUp, syncedLook, level);
		// A return from free flight levels the screen around the chosen look. Carrying the incline at the same time
		// would swing a look at the planet toward its horizon. Tick interpolation serves camera and targeting alike.
		// The tilt ended and the yaw took the screen heading. The last step of the tilt is a fraction of a degree, but
		// carried after that it moved a yaw close to straight down by 20 degrees, and the screen rolled with it.
		if (freeReturnTicks <= 0 && !placed && !tiltEnds) {
			carryIncline(player, layout, face, lastFace, last, up, level);
		}
		// Bound the final screen orientation, after gaze has been carried and the new look projected. Limiting
		// the reference normal before that pitch change still allowed a near-vertical look to flip screen up.
		Vector3f before = look(player.yRotO, player.xRotO);
		Vector3f after = look(player.getYRot(), player.getXRot());
		Vector3f carriedUp = new Quaternionf().rotationTo(before, after).transform(new Vector3f(screenUpO));
		float roll = (float) Math.atan2(new Vector3f(carriedUp).cross(screenUp).dot(after), carriedUp.dot(screenUp));
		float limit = (freeReturnTicks > 0 ? 9.0F : 2.5F) * Mth.DEG_TO_RAD;
		new Quaternionf().rotationAxis(Math.clamp(roll, -limit, limit), after).transform(carriedUp, screenUp);
		screenUp.fma(-screenUp.dot(after), after).normalize();
	}

	private void carryIncline(LocalPlayer player, SeamLayout layout, int face, int lastFace,
									Vector3f last, Vector3f up, Quaternionf level) {
		if (face != lastFace) {
			// The crossing turned the look by the face motion, so the last up turns the same way.
			int[] m = layout.motion(lastFace, face);
			last.set(m[0] * last.x + m[1] * last.y + m[2] * last.z, m[3] * last.x + m[4] * last.y + m[5] * last.z, m[6] * last.x + m[7] * last.y + m[8] * last.z);
		}
		if (last.distanceSquared(up) < 1.0E-12F) {
			return;
		}
		// A glide keeps its look where the player put it: carried, a fast glide over a small rounding turned the look 90
		// degrees in a few ticks, down to the new face and into the ground there. The screen still levels with the tilt.
		// The level comes over some ticks: at once, a fast glide over a small rounding rolled the screen with a jerk.
		if (player.isFallFlying()) {
			Vector3f before = new Vector3f(screenUp);
			upright(screenUp, syncedLook, level);
			glideRoll += (float) Math.atan2(new Vector3f(screenUp).cross(before).dot(syncedLook), screenUp.dot(before));
			return;
		}
		if (face != lastFace && last.dot(up) < SEAM_CARRY_MIN_COS) {
			// The view did not tilt with the ground, so the up turns by a whole face at the seam. The camera eases that
			// turn (see CameraMixin), and the look keeps its direction. Carried, it turned 90 degrees in one tick.
			return;
		}
		float yRot = player.getYRot();
		float xRot = player.getXRot();
		Vector3f look = look(yRot, xRot);
		Vector3f normal = level.transform(new Vector3f(0, 1, 0));
		Vector3f forward = heading(look, level);
		// Stabilized gaze follows only the forward incline; sideways gravity cannot yaw or bank the screen.
		float change = incline(up, normal, forward) - incline(last, normal, forward);
		change = (float) Math.atan2(Math.sin(change), Math.cos(change));
		float facePitch = (float) Math.atan2(-look.dot(normal), screenUp.dot(normal));
		change = Math.clamp(facePitch + change, -MAX_PITCH * Mth.DEG_TO_RAD, MAX_PITCH * Mth.DEG_TO_RAD) - facePitch;
		Quaternionf carry = new Quaternionf().rotationAxis(change, new Vector3f(normal).cross(forward).normalize());
		Vector3f carried = carry.transform(look(yRot, xRot));
		player.setYRot(yaw(carried, yRot));
		player.setXRot(pitch(carried));
		// The camera shows the carry from the last look over the tick, so the sway moves only at the end of the tick.
		player.yBob += player.getYRot() - yRot;
		player.xBob += player.getXRot() - xRot;
		// The head and body keep their yaw relative to the look, or the model in third person turns a tick late.
		player.yHeadRot += player.getYRot() - yRot;
		player.yBodyRot += player.getYRot() - yRot;
		carry.transform(screenUp);
		syncedLook.set(look(player.getYRot(), player.getXRot()));
		upright(screenUp, syncedLook, level);
	}

	/** The forward/backward component of gravity's tilt, measured in the supporting plane. */
	private float incline(Vector3f up, Vector3f normal, Vector3f forward) {
		return (float) Math.atan2(up.dot(forward), up.dot(normal));
	}

	/**
	 * The up of the screen for the local player in the face frame, at the end of this tick and at its start. It is kept
	 * as a direction and turned with the look, as games with round planets keep the camera. Worked out from the
	 * angles, it comes from the small part of a look close to straight down that is not straight down, so near there
	 * a small change spun the screen, and the screen shook or rolled over.
	 */
	private final Vector3f screenUp = new Vector3f(0.0F, 1.0F, 0.0F);
	private final Vector3f screenUpO = new Vector3f(0.0F, 1.0F, 0.0F);
	/** The look that {@link #screenUp} belongs to. */
	private final Vector3f syncedLook = new Vector3f(0.0F, 0.0F, 1.0F);
	/** Whether {@link #screenUp} is unset, or was last synced in the face frame or in a tilted view frame. */
	private enum ScreenUp { NONE, FLAT, TILTED }
	private ScreenUp screenUpState = ScreenUp.NONE;

	/**
	 * Gives the yaw the heading of the screen when the view frame turns back to the face frame, where the screen up
	 * comes from the yaw again. A look near straight down can be a little past it, and its yaw then points away from
	 * the screen heading: the screen spun half a turn the tick the tilt ended, and the keys walked the other way.
	 */
	private void yawToScreenHeading(LocalPlayer player) {
		float yRot = player.getYRot();
		float change = yaw(heading(look(yRot, player.getXRot()), new Quaternionf()), yRot) - yRot;
		player.setYRot(yRot + change);
		player.yRotO += change;
		swayHand(player, change, 0.0F);
	}

	/**
	 * Moves the sway of the held item with a change of the look that the screen does not show. The sway trails the yaw
	 * and pitch, so a yaw that jumps half a turn at a look close to straight down swung the hand across the screen.
	 */
	private void swayHand(LocalPlayer player, float yawChange, float pitchChange) {
		player.yBob += yawChange;
		player.yBobO += yawChange;
		player.xBob += pitchChange;
		player.xBobO += pitchChange;
	}

	/**
	 * Brings the screen up in line with the look of the player. Over a flat face it is the up that vanilla shows. A
	 * change of the look from elsewhere, such as vanilla or the server, carries it along by the shortest turn.
	 */
	void syncScreenUp(LocalPlayer player, Quaternionf view) {
		boolean identity = isIdentity(view) && !free;
		if (identity && screenUpState == ScreenUp.TILTED) {
			yawToScreenHeading(player);
		}
		Vector3f look = look(player.getYRot(), player.getXRot());
		if (screenUpState == ScreenUp.NONE || identity) {
			screenUp.set(faceScreenUp(player.getYRot(), player.getXRot()));
			screenUpO.set(faceScreenUp(player.yRotO, player.xRotO));
		} else if (!look.equals(syncedLook, 1.0E-6F)) {
			new Quaternionf().rotationTo(syncedLook, look).transform(screenUp);
			if (!free) {
				upright(screenUp, look, view);
			}
		}
		syncedLook.set(look);
		screenUpState = identity ? ScreenUp.FLAT : ScreenUp.TILTED;
	}

	/**
	 * Project the leveling reference onto the screen. At the exact viewing pole, retain its heading; waiting until
	 * ten degrees beyond the pole to resume leveling would produce a sudden roll during an oblique handoff.
	 */
	private void upright(Vector3f up, Vector3f look, Quaternionf view) {
		Vector3f viewUp = view.transform(new Vector3f(0.0F, 1.0F, 0.0F));
		float along = viewUp.dot(look);
		if (new Vector3f(viewUp).cross(look).lengthSquared() > 1.0E-8F) {
			up.set(viewUp).fma(-along, look).normalize();
		} else {
			up.fma(-up.dot(look), look).normalize();
		}
	}

	/** The direction the screen faces level in the view frame, from the look and the screen up. */
	Vector3f heading(Vector3f look, Quaternionf view) {
		Vector3f viewUp = view.transform(new Vector3f(0.0F, 1.0F, 0.0F));
		Vector3f heading = new Vector3f(look).mul(screenUp.dot(viewUp)).fma(-look.dot(viewUp), screenUp);
		// A command teleport can change the control frame before the next camera tick transports screenUp.
		// If both screen axes lie in the new horizontal plane, their projected heading is exactly zero.
		if (heading.lengthSquared() < 1.0E-12F) {
			heading.set(look).fma(-look.dot(viewUp), viewUp);
			if (heading.lengthSquared() < 1.0E-12F) return view.transform(new Vector3f(0, 0, 1));
		}
		return heading.normalize();
	}

	/** The up of the screen of the local player for the camera, in the face frame. */
	Vector3f screenUp(LocalPlayer player, float partialTicks) {
		syncScreenUp(player, screenFrame(player, 1.0F));
		Vector3f before = look(player.yRotO, player.xRotO);
		Vector3f after = look(player.getYRot(), player.getXRot());
		Quaternionf turn = new Quaternionf().rotationTo(before, after);
		Vector3f carriedUp = turn.transform(new Vector3f(screenUpO));
		float roll = (float) Math.atan2(new Vector3f(carriedUp).cross(screenUp).dot(after), carriedUp.dot(screenUp));
		// Follow the same shortest look arc as targeting, then interpolate only the bounded roll about it.
		// Blending up vectors and reprojecting can accelerate roll mid-tick or collapse near a viewing pole.
		turn = new Quaternionf().slerp(turn, partialTicks);
		Vector3f forward = turn.transform(before);
		Vector3f up = turn.transform(new Vector3f(screenUpO));
		return new Quaternionf().rotationAxis(roll * partialTicks, forward).transform(up).normalize();
	}

	/** The roll about the look that the camera adds to {@link #screenUp}, in radians. */
	float glideRoll(float partialTicks) {
		return Mth.lerp(partialTicks, glideRollO, glideRoll);
	}

	/**
	 * The frame of a lock for the local player, eased with the lock: a lock that begins or ends in the air would turn
	 * the view in one tick from the frame of its face to the frame of the pull. Other entities have the frame of the lock at once.
	 */
	private Quaternionf withLock(SeamLayout layout, Entity entity, float partialTicks, java.util.function.Supplier<Quaternionf> free) {
		boolean locked = GravityLock.locked(entity);
		float t = entity instanceof LocalPlayer ? Mth.lerp(partialTicks, lockWeightO, lockWeight) : locked ? 1.0F : 0.0F;
		if (t <= 0.0F || !locked && !hasLastLocked) {
			return free.get();
		}
		Quaternionf held = locked ? lockedFrame(layout, entity) : new Quaternionf(lastLocked);
		return t >= 1.0F ? held : free.get().slerp(held, t * t * (3.0F - 2.0F * t));
	}

	/** The unlocked smooth orientation reference at a body center. */
	private Quaternionf frameAt(SeamLayout layout, Vec3 center, boolean local) {
		Vec3 gravity = layout.gravity.directionAt(center.x, center.y, center.z);
		if (gravity == null) {
			return local && hasSpaceFrame && SeamInteraction.regionFace(layout, center.x, center.z) == SeamLayout.SPACE
				? new Quaternionf(spaceFrame) : new Quaternionf();
		}
		Vector3f up = new Vector3f((float) -gravity.x, (float) -gravity.y, (float) -gravity.z);
		return local && hasSpaceFrame && SeamInteraction.regionFace(layout, center.x, center.z) == SeamLayout.SPACE
			? new Quaternionf().rotationTo(spaceFrame.transform(new Vector3f(0.0F, 1.0F, 0.0F)), up).mul(spaceFrame)
			: new Quaternionf().rotationTo(new Vector3f(0.0F, 1.0F, 0.0F), up);
	}

	/**
	 * Carries {@link #spaceFrame} to the up at the player. It starts upright in the storage frame, or turned half a turn
	 * when the up points down there, so the first turn is never more than a quarter turn.
	 */
	void tickSpaceFrame(LocalPlayer player, SeamLayout layout, int face) {
		if (face != SeamLayout.SPACE) {
			hasSpaceFrame = false;
			return;
		}
		Vec3 center = player.position().add(0.0, player.getBbHeight() / 2.0, 0.0);
		Vec3 gravity = layout.gravity.directionAt(center.x, center.y, center.z);
		if (gravity == null) {
			// A genuine zero of the field supplies no new up. Retain the previous orientation.
			return;
		}
		Vector3f up = new Vector3f((float) -gravity.x, (float) -gravity.y, (float) -gravity.z).normalize();
		if (!hasSpaceFrame) {
			spaceFrame.identity();
			if (up.y < 0.0F) {
				spaceFrame.rotationX((float) Math.PI);
			}
			hasSpaceFrame = true;
		}
		spaceFrame.premul(new Quaternionf().rotationTo(spaceFrame.transform(new Vector3f(0.0F, 1.0F, 0.0F)), up)).normalize();
	}

	/**
	 * Starts, keeps or ends {@link #freeFrame}. It holds in creative or spectator flight in the space region, and for
	 * every player past the exosphere. This is a view-only boundary: gravity persists in vacuum. The last leveled
	 * reference starts the free view without a roll; the retained springs ease its return without changing the look.
	 */
	private void tickFreeFrame(LocalPlayer player, SeamLayout layout, int face, boolean flying, boolean held) {
		int region = layout == null || !layout.hasSpace() ? -1 : face;
		boolean placed = region >= 0 && (lastUpFace < 0 || teleported(layout, lastUpFace, region, player.position()));
		if (freeRegion >= 0 && region >= 0 && region != freeRegion) {
			Quaternionf motion = SeamRenderer.motionRotation(layout.motion(freeRegion, region));
			freeFrame.premul(motion);
			lastView.premul(motion);
		}
		freeRegion = region;
		if (placed) {
			free = false;
			freeReturnTicks = 0;
			lastView.set(region == SeamLayout.SPACE ? targetViewFrame(player, 1.0F) : new Quaternionf());
		}
		boolean holds = false;
		if (region >= 0 && !held && !player.isFallFlying() && !player.isPassenger() && !BarrelRoll.rolling(player)) {
			Vec3 p = layout.cubeOffset(region, player.getX(), player.getY(), player.getZ());
			// A gap on the way back keeps the frame from starting and ending each tick at the exosphere. The space
			// region has its own gap between the limits to leave and to come back.
			double gap = free ? FREE_RETURN_GAP : 0.0;
			holds = region == SeamLayout.SPACE && (flying || p.length() > layout.gravity.exosphereRadius() - gap);
		}
		if (!holds) {
			if (free) {
				// Mouse input can turn the free frame between ticks, immediately before flight ends. Seed the
				// springs from that latest orientation, rather than the preceding tick's potentially inverted up.
				if (region >= 0) {
					retainFreeView(player, layout, region);
				}
				free = false;
				freeReturnTicks = FREE_RETURN_TICKS;
			}
			return;
		}
		if (!free) {
			freeFrame.set(lastView);
			free = true;
			freeReturnTicks = 0;
		}
	}

	private void retainFreeView(LocalPlayer player, SeamLayout layout, int face) {
		syncScreenUp(player, freeFrame);
		Quaternionf toCube = SeamRenderer.motionRotation(layout.rotation(face));
		Quaternionf held = new Quaternionf(toCube).mul(freeFrame);
		gaze.reset(held);
		// A looping free frame can have its up almost along the look. Its projection is then ill-conditioned:
		// even bounded endpoint roll can spin between render fractions. Start leveling from the actual screen up.
		Vector3f up = held.transform(new Vector3f(0, 1, 0));
		Vector3f shown = toCube.transform(new Vector3f(screenUp));
		surface.reset(new Quaternionf().rotationTo(up, shown).mul(held));
		hasGaze = true;
	}

	private boolean freeView(Entity entity) {
		return free && entity == viewPlayer && SeamLayout.of(entity.level()) == viewLayout;
	}

	/** Whether this local player's camera has initialized its shared look and orientation history. */
	boolean hasView(Entity entity) {
		return hasGaze && entity == viewPlayer && SeamLayout.of(entity.level()) == viewLayout && !BarrelRoll.rolling(entity);
	}

	/** The stabilized face camera reference, or the retained orbital/free-space reference. */
	Quaternionf viewFrame(Entity entity, float partialTicks) {
		if (freeView(entity)) {
			return new Quaternionf(freeFrame);
		}
		if (hasView(entity)) {
			int face = SeamInteraction.regionFace(viewLayout, entity.getX(), entity.getZ());
			if (face >= 0) {
				return SeamRenderer.motionRotation(viewLayout.rotation(face)).conjugate().mul(gaze.frame(partialTicks));
			}
		}
		return targetViewFrame(entity, partialTicks);
	}

	/** Roll and mouse yaw use the leveled supporting face, or the retained free-space reference. */
	Quaternionf screenFrame(Entity entity, float partialTicks) {
		if (freeView(entity)) {
			return new Quaternionf(freeFrame);
		}
		SeamLayout layout = SeamLayout.of(entity.level());
		int face = layout == null ? -1 : SeamInteraction.regionFace(layout, entity.getX(), entity.getZ());
		if (hasView(entity) && face >= 0) {
			return SeamRenderer.motionRotation(layout.rotation(face)).conjugate().mul(surface.frame(partialTicks));
		}
		return face >= 0 && face != SeamLayout.SPACE ? new Quaternionf() : viewFrame(entity, partialTicks);
	}

	/** Gravity and the accessibility/Steadfast overrides supply an up target, never a forced gaze direction. */
	private Quaternionf targetViewFrame(Entity entity, float partialTicks) {
		SeamLayout layout = SeamLayout.of(entity.level());
		// Under Steadfast the pull stays straight down in the face frame, so the view does too.
		if (layout == null || entity instanceof LocalPlayer && BarrelRoll.rolling(entity)) {
			return new Quaternionf();
		}
		return withLock(layout, entity, partialTicks, () -> freeViewFrame(layout, entity, partialTicks));
	}

	private Quaternionf freeViewFrame(SeamLayout layout, Entity entity, float partialTicks) {
		Vec3 center = entity.getPosition(partialTicks).add(0.0, entity.getBbHeight() / 2.0, 0.0);
		boolean local = entity instanceof LocalPlayer;
		Quaternionf physical = frameAt(layout, center, local);
		if (!local || ClientConfig.edgeCameraTilt() || SeamInteraction.regionFace(layout, center.x, center.z) == SeamLayout.SPACE) {
			return physical;
		}
		Vec3 point = center.add(viewOffsetO.lerp(viewOffset, partialTicks));
		Vec3 down = CubeSurface.down(layout, point.x, point.y, point.z, TILT_OFF_RADIUS);
		Quaternionf ground = down == null ? new Quaternionf()
			: new Quaternionf().rotationTo(0.0F, 1.0F, 0.0F, (float) -down.x, (float) -down.y, (float) -down.z);
		float blend = flightWeight(partialTicks);
		return ground.slerp(physical, blend * blend * (3.0F - 2.0F * blend));
	}

	/** Smoothed eye/free-flight reference carried in cube axes. The grounded avatar uses {@link FlightPhysics#modelFrame}. */
	Quaternionf bodyFrame(Entity entity, float partialTicks) {
		SeamLayout layout = SeamLayout.of(entity.level());
		if (layout == null) {
			return new Quaternionf();
		}
		if (eyes.active() && entity == viewPlayer && layout == viewLayout && !GravityLock.locked(entity)) {
			int face = SeamInteraction.regionFace(layout, entity.getX(), entity.getZ());
			if (face >= 0) {
				return SeamRenderer.motionRotation(layout.rotation(face)).conjugate().mul(eyes.frame(partialTicks));
			}
		}
		Vec3 center = entity.getPosition(partialTicks).add(0.0, entity.getBbHeight() / 2.0, 0.0);
		Vec3 down = GravityMotion.down(entity, center);
		Vector3f up = new Vector3f((float) -down.x, (float) -down.y, (float) -down.z);
		return entity instanceof LocalPlayer && hasSpaceFrame && SeamInteraction.regionFace(layout, center.x, center.z) == SeamLayout.SPACE
			? new Quaternionf().rotationTo(spaceFrame.transform(new Vector3f(0.0F, 1.0F, 0.0F)), up).mul(spaceFrame)
			: new Quaternionf().rotationTo(0.0F, 1.0F, 0.0F, up.x, up.y, up.z);
	}

	/**
	 * The frame of a Steadfast lock: the face frame, which is the storage frame on a face. In space, whose storage is in
	 * the frame of the UP face, it is the frame of the face of the lock.
	 */
	private Quaternionf lockedFrame(SeamLayout layout, Entity entity) {
		if (SeamInteraction.regionFace(layout, entity.getX(), entity.getZ()) != SeamLayout.SPACE) {
			return new Quaternionf();
		}
		Vec3 down = layout.faceDown(GravityLock.lockFace(layout, entity));
		return new Quaternionf().rotationTo(0.0F, 1.0F, 0.0F, (float) -down.x, (float) -down.y, (float) -down.z);
	}

	/** How far the body is in flight, from 0 on the ground to 1 in flight. */
	float flightWeight(float partialTicks) {
		return Mth.lerp(partialTicks, weightO, weight);
	}

	/**
	 * Mouse yaw follows the leveled surface reference; pitch follows screen right. The two mouse axes are independent:
	 * slope compensation here made a horizontal turn unexpectedly climb or dive. Automatic incline changes belong
	 * to carryLook. Input uses the displayed frame and turns both interpolation endpoints at once.
	 */
	boolean turn(LocalPlayer player, double xo, double yo) {
		float partialTicks = player.level().tickRateManager().isEntityFrozen(player) ? 1.0F
			: Minecraft.getInstance().getDeltaTracker().getGameTimeDeltaPartialTick(true);
		Quaternionf frame = screenFrame(player, partialTicks);
		// Past the exosphere the frame can be the storage frame, where vanilla would clamp the pitch.
		if (isIdentity(frame) && isIdentity(viewFrame(player, 1.0F)) && !free) {
			return false;
		}
		// The mouse handler turns the player every frame, also by nothing. The look through the frame and back changes
		// by a rounding error each time, which adds up to a slow drift.
		if (xo == 0.0 && yo == 0.0) {
			return true;
		}
		float yawChange = (float) xo * 0.15F;
		float pitchChange = (float) yo * 0.15F;
		Vector3f shownUp = screenUp(player, partialTicks);
		Vec3 direction = viewLook(player, partialTicks, player.getViewVector(partialTicks));
		Vector3f look = new Vector3f((float) direction.x, (float) direction.y, (float) direction.z);
		Vector3f up = frame.transform(new Vector3f(0.0F, 1.0F, 0.0F));
		Quaternionf yawTurn = new Quaternionf().rotationAxis(-yawChange * Mth.DEG_TO_RAD, up);
		// The pitch from the look and the screen up, which goes past 90 where the look went over straight down.
		float pitch = (float) Math.toDegrees(Math.atan2(-look.dot(up), shownUp.dot(up)));
		// Automatic leveling can temporarily carry the displayed view past a limit. Bound only the new input:
		// pulling the existing pitch back into range here turns a small mouse movement into a reverse snap.
		float change = pitchChange >= 0.0F ? Math.min(pitchChange, Math.max(0.0F, MAX_PITCH - pitch))
			: Math.max(pitchChange, Math.min(0.0F, -MAX_PITCH - pitch));
		// Past the exosphere the pitch past the limit turns the frame over with the look, about the screen right.
		float over = free ? pitchChange - change : 0.0F;
		change += over;
		// Down about the right of the screen, then right about the up of the frame. Both keep the screen upright. The
		// last look turns the same way, as vanilla adds the change to both.
		Vector3f right = new Vector3f(shownUp).cross(look).normalize();
		Quaternionf turn = new Quaternionf(yawTurn)
			.mul(new Quaternionf().rotationAxis(change * Mth.DEG_TO_RAD, right));
		Vector3f turned = turn.transform(look(player.getYRot(), player.getXRot()));
		Vector3f oldLook = turn.transform(look(player.yRotO, player.xRotO));
		turn.transform(screenUp);
		turn.transform(screenUpO);
		if (over != 0.0F) {
			freeFrame.premul(new Quaternionf().rotationAxis(over * Mth.DEG_TO_RAD, yawTurn.transform(right))).normalize();
		}
		float newYRot = yaw(turned, player.getYRot());
		float newXRot = pitch(turned);
		// The hand sways by the turn the screen shows, as in vanilla, and not by the larger turn of the yaw near straight down.
		swayHand(player, newYRot - player.getYRot() - yawChange, newXRot - player.getXRot() - change);
		player.setYRot(newYRot);
		player.setXRot(newXRot);
		player.yRotO = yaw(oldLook, newYRot);
		player.xRotO = pitch(oldLook);
		syncedLook.set(look(player.getYRot(), player.getXRot()));
		return true;
	}

	/**
	 * The yaw that the movement keys walk along: the forward of the screen, level in the view frame. Near an edge the
	 * view frame tilts the camera, so a look that the screen shows 45 degrees down can be straight down in the face.
	 * There the yaw of the face turned far with a small mouse move and flipped past the vertical, and W walked away
	 * from where the screen looked.
	 */
	float moveYaw(LocalPlayer player) {
		Quaternionf frame = screenFrame(player, 1.0F);
		if (CubeFlight.inFrame() || isIdentity(frame)) {
			return player.getYRot();
		}
		syncScreenUp(player, frame);
		return yaw(heading(look(player.getYRot(), player.getXRot()), frame), player.getYRot());
	}

	/** The yaw in a view frame of the heading of the screen, for {@link CubeFlight#airborneMoveFrame}. */
	float yawInFrame(LocalPlayer player, Quaternionf frame) {
		syncScreenUp(player, screenFrame(player, 1.0F));
		Vector3f heading = new Quaternionf(frame).conjugate().transform(heading(look(player.getYRot(), player.getXRot()), frame));
		return yaw(heading, player.getYRot());
	}

	void crossed(LocalPlayer player, int[] m) {
		screenUp.set(turnLook(m, screenUp));
		// A rider crosses when the packet of its vehicle comes, between two ticks, and the frames until the next tick
		// blend from the last screen up. Unturned, it rolled the view about 30 degrees, and the seam correction held that
		// roll and the light of entities and the held item that turns with it, then eased it out.
		screenUpO.set(turnLook(m, screenUpO));
		syncedLook.set(look(player.getYRot(), player.getXRot()));
	}
}
