package dev.vanadium.client;

import dev.vanadium.cube.SeamLayout;
import dev.vanadium.gravity.GravityEntityAccess;
import dev.vanadium.gravity.GravityLock;
import dev.vanadium.seam.SeamCrossing;
import dev.vanadium.seam.SeamInteraction;
import dev.vanadium.space.CelestialWorld;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.SectionPos;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import org.joml.Quaternionf;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.joml.Vector3f;
import java.util.function.Consumer;

/**
 * Flight, avatar and gaze references for the local player. Elytra and eye placement follow a retained gravity
 * reference. Powered flight and the upright avatar share a camera-independent reference softening changes of face.
 *
 * <p>Stabilized gaze has a separate, damped reference in cube-world coordinates:
 * rapid changes of body orientation do not wrench the view around. Mouse look acts on that reference without
 * filtering.
 * All state here is used on the client thread only.
 */
public final class CubeFlight {
	private static final FlightCamera CAMERA = new FlightCamera();
	private static final FlightPhysics PHYSICS = new FlightPhysics(CAMERA);

	private CubeFlight() {}

	/** Release the old player and level on disconnect; an explicit handoff then seeds the incoming view. */
	public static void reset() {
		CAMERA.reset();
		PHYSICS.clearControls();
	}

	public static void prepareBodyTransfer(dev.vanadium.network.CubeNetworking.BodyTransferPayload payload) {
		CAMERA.prepareBodyTransfer(payload);
	}

	/** Only an explicit server handoff bypasses the dimension loading screen; normal respawns keep it. */
	public static boolean finishBodyTransfer(LocalPlayer player) {
		var layout = SeamLayout.of(player.level());
		var pending = CAMERA.takeTransfer(layout);
		if (pending == null) return false;
		reset();
		CAMERA.resume(player, layout, pending);
		return true;
	}

	/** Eases the frame in or out, then makes a crossing of a diagonal when the player flew past it. */
	public static void tick(LocalPlayer player) {
		SeamLayout tickLayout = SeamLayout.of(player.level());
		if (!CAMERA.tracks(player, tickLayout)) {
			CAMERA.bind(player, tickLayout);
			PHYSICS.clearControls();
		}
		carryCelestialFrame(player, tickLayout);
		boolean wide = tickLayout != null && player.getAbilities().flying && !player.isFallFlying() && !player.isPassenger();
		boolean held = tickLayout != null && GravityLock.locked(player);
		boolean flies = tickLayout != null && SeamCrossing.flies(player);
		CAMERA.blend(player, tickLayout, wide, held, flies);
		if (flies || !player.isPassenger() && !player.isSpectator() || SeamCrossing.ridden(player.getRootVehicle()) == player) {
			cross(player, flies);
		}
		// Crossing may have moved the player into another storage face. Sample the new frame for this tick.
		var layout = SeamLayout.of(player.level());
		int face = layout == null ? -1 : SeamInteraction.regionFace(layout, player.getX(), player.getZ());
		CAMERA.tickEyes(player, layout, face);
		CAMERA.tickSpaceFrame(player, layout, face);
		PHYSICS.tickControls(player, layout, face);
		CAMERA.finishTick(player, layout, face, wide, held, flies);
	}

	/**
	 * A free camera retains its inertial orientation while the terrain's body-local frame spins underneath it.
	 * This carries only the view: powered flight keeps body-local position and velocity, like its ground-relative
	 * controls. Rotating the position here would inject a sideways step proportional to the planet's radius.
	 */
	private static void carryCelestialFrame(LocalPlayer player, SeamLayout layout) {
		var system = CelestialWorld.of(player.level());
		if (layout == null || layout.nether || system == null || !system.active(layout.body)) {
			CAMERA.celestialFrame.reset();
			return;
		}
		// Sample on the ground too. A network snapshot may replace the simulation
		// between two renders, before the client clock has caught up with it.
		var turn = CAMERA.celestialFrame.sample(system, layout.body, CelestialWorld.clientFrameRevision(),
			CelestialWorld.ticks(player.level()), CelestialWorld.rate(player.level()));
		if (CAMERA.free() && !GravityLock.locked(player)
			&& layout.regionAt(Mth.floor(player.getX()), Mth.floor(player.getZ())) == SeamLayout.SPACE) {
			CAMERA.carryBodyRotation(player, layout, turn);
		}
	}

	public static @Nullable Quaterniond skyRotation(ClientLevel level, float partialTicks) {
		LocalPlayer player = Minecraft.getInstance().player;
		if (player == null || player.level() != level || !CAMERA.tracks(player, SeamLayout.of(level))) return null;
		return CAMERA.celestialFrame.interpolated(CelestialWorld.of(level), partialTicks);
	}

	/** The up of the screen that vanilla shows for a look of yaw and pitch in the face frame. */
	static Vector3f faceScreenUp(float yRot, float xRot) {
		return new Quaternionf().rotationYXZ((float) Math.PI - yRot * Mth.DEG_TO_RAD, -xRot * Mth.DEG_TO_RAD, 0.0F).transform(new Vector3f(0.0F, 1.0F, 0.0F));
	}

	/** The up of the screen of the local player for the camera, in the face frame. */
	public static Vector3f screenUp(LocalPlayer player, float partialTicks) {
		return CAMERA.screenUp(player, partialTicks);
	}

	/** The roll about the look that the camera adds to {@link #screenUp}, in radians. */
	public static float glideRoll(float partialTicks) {
		return CAMERA.glideRoll(partialTicks);
	}

	/** Ticks before Steadfast ends in which the view wobbles, and the largest roll of the wobble in degrees. */
	private static final float WOBBLE_TICKS = 100.0F;
	private static final float WOBBLE_DEGREES = 5.0F;

	/**
	 * A roll of the view, in radians, that warns that Steadfast runs out: it grows over the last 5 s. The effect of
	 * worn heavy boots is ambient and lasts 1 s at a time, and it does not wobble.
	 */
	public static float steadfastWobble(LocalPlayer player, float partialTicks) {
		MobEffectInstance effect = player.getEffect(GravityLock.STEADFAST);
		if (effect == null || effect.isAmbient() || effect.isInfiniteDuration()) {
			return 0.0F;
		}
		float left = effect.getDuration() - partialTicks;
		if (left >= WOBBLE_TICKS) {
			return 0.0F;
		}
		float strength = 1.0F - Math.max(left, 0.0F) / WOBBLE_TICKS;
		return strength * WOBBLE_DEGREES * Mth.DEG_TO_RAD * Mth.sin((player.tickCount + partialTicks) * Mth.TWO_PI / 20.0F);
	}

	/** The up of the screen that vanilla shows, for the camera. */
	public static Vector3f vanillaScreenUp(float yRot, float xRot) {
		return faceScreenUp(yRot, xRot);
	}

	/** Powered flight uses ground-relative controls; an elytra uses the physical body frame. */
	public static Quaternionf frame(Entity entity, float partialTicks) {
		return PHYSICS.frame(entity, partialTicks);
	}

	static boolean isIdentity(Quaternionf q) {
		return Math.abs(q.x) < 1.0E-6F && Math.abs(q.y) < 1.0E-6F && Math.abs(q.z) < 1.0E-6F;
	}

	/** The look of yaw and pitch, in degrees, as a unit direction. */
	public static Vector3f look(float yRot, float xRot) {
		// Vanilla's lookup-table trig quantizes small automatic turns; converting back each tick accumulated drift.
		double yaw = Math.toRadians(yRot);
		double pitch = Math.toRadians(xRot);
		double horizontal = Math.cos(pitch);
		return new Vector3f((float) (-Math.sin(yaw) * horizontal), (float) -Math.sin(pitch), (float) (Math.cos(yaw) * horizontal));
	}

	/**
	 * Yaw of a unit direction, in degrees, near a yaw it continues from. At the exact viewing pole keep the heading;
	 * the precise look calculation still retains real mouse turns immediately beside that pole.
	 */
	static float yaw(Vector3f look, float near) {
		if (look.x * look.x + look.z * look.z < 1.0E-12F) {
			return near;
		}
		return near + Mth.wrapDegrees((float) Math.toDegrees(Math.atan2(-look.x, look.z)) - near);
	}

	static float pitch(Vector3f look) {
		// Near a pole, float Y rounds toward +/-1 while X/Z still retain precise angular information.
		return (float) Math.toDegrees(Math.atan2(-look.y, Math.hypot(look.x, look.z)));
	}

	/** Yaw and pitch in a frame for a look of yaw and pitch in the face frame. */
	public static float[] anglesIn(Quaternionf frame, float yRot, float xRot) {
		Vector3f local = new Quaternionf(frame).conjugate().transform(look(yRot, xRot));
		return new float[] {yaw(local, yRot), pitch(local)};
	}

	/** Whether this local player's camera has initialized its shared look and orientation history. */
	public static boolean hasView(Entity entity) {
		return CAMERA.hasView(entity);
	}

	/** The stabilized face camera reference, or the retained orbital/free-space reference. */
	public static Quaternionf viewFrame(Entity entity, float partialTicks) {
		return CAMERA.viewFrame(entity, partialTicks);
	}

	/** Roll and mouse yaw use the leveled supporting face, or the retained free-space reference. */
	public static Quaternionf screenFrame(Entity entity, float partialTicks) {
		return CAMERA.screenFrame(entity, partialTicks);
	}

	/** Smoothed eye/free-flight reference carried in cube axes. The grounded avatar uses {@link #modelFrame}. */
	public static Quaternionf bodyFrame(Entity entity, float partialTicks) {
		return CAMERA.bodyFrame(entity, partialTicks);
	}

	/**
	 * The avatar settles upright to its supporting face, including ordinary jumps. Its ground reference is retained
	 * in cube axes, so a handoff does not instantly turn the skin by ninety degrees. Only that short transition
	 * tilts a grounded avatar; the separately smoothed eye reference cannot leave its feet floating on a flat face.
	 * Elytra uses its free-flight reference. Turned models retain the collision center as their pivot.
	 */
	public static Quaternionf modelFrame(LocalPlayer player, float partialTicks) {
		return PHYSICS.modelFrame(player, partialTicks);
	}

	/** How far the body is in flight, from 0 on the ground to 1 in flight. */
	public static float flightWeight(float partialTicks) {
		return CAMERA.flightWeight(partialTicks);
	}

	/**
	 * Mouse yaw follows the leveled surface reference; pitch follows screen right. The two mouse axes are independent:
	 * slope compensation here made a horizontal turn unexpectedly climb or dive. Automatic incline changes belong
	 * to carryLook. Input uses the displayed frame and turns both interpolation endpoints at once.
	 */
	public static boolean turn(LocalPlayer player, double xo, double yo) {
		return CAMERA.turn(player, xo, yo);
	}

	/**
	 * The yaw that the movement keys walk along: the forward of the screen, level in the view frame. Near an edge the
	 * view frame tilts the camera, so a look that the screen shows 45 degrees down can be straight down in the face.
	 * There the yaw of the face turned far with a small mouse move and flipped past the vertical, and W walked away
	 * from where the screen looked.
	 */
	public static float moveYaw(LocalPlayer player) {
		return CAMERA.moveYaw(player);
	}

	/**
	 * Free steering in space uses physical up. Ordinary movement over a face, including a jump, keeps its heading
	 * projected onto that face so pressing forward does not push the feet down into an uphill obstacle.
	 * Creative and elytra flight already move in their physics frame.
	 */
	public static @Nullable Quaternionf airborneMoveFrame(LocalPlayer player) {
		SeamLayout layout = SeamLayout.of(player.level());
		if (PHYSICS.inFrame() || layout == null || SeamInteraction.regionFace(layout, player.getX(), player.getZ()) != SeamLayout.SPACE) {
			return null;
		}
		Quaternionf frame = bodyFrame(player, 1.0F);
		return isIdentity(frame) ? null : frame;
	}

	/** The yaw in a view frame of the heading of the screen, for {@link #airborneMoveFrame}. */
	public static float yawInFrame(LocalPlayer player, Quaternionf frame) {
		return CAMERA.yawInFrame(player, frame);
	}

	/** A vector in a frame, turned into the face frame. */
	public static Vec3 fromFrame(Quaternionf frame, Vec3 v) {
		return turn(frame, v);
	}

	/**
	 * Starts vanilla flight physics in its control frame: velocity and look turn into that frame. An identity frame
	 * still enters, so ordinary airborne steering cannot mistake ground-aligned creative flight for a fall.
	 */
	public static boolean enterFrame(LocalPlayer player) {
		return PHYSICS.enterFrame(player);
	}

	/** Ends flight physics in the air frame: the velocity turns back, and the look is the one from before. */
	public static void leaveFrame(LocalPlayer player) {
		PHYSICS.leaveFrame(player);
	}

	public static boolean inFrame() {
		return PHYSICS.inFrame();
	}

	/**
	 * Runs a move of vanilla, which collides with blocks in the face frame, from inside the air frame: the move and the
	 * velocity turn into the face frame for it and back after.
	 */
	public static void moveInFaceFrame(LocalPlayer player, Vec3 delta, Consumer<Vec3> move) {
		PHYSICS.moveInFaceFrame(player, delta, move);
	}

	/** Powered ascent/descent uses exactly the same reference as flight travel and braking. */
	public static Vec3 upInFrame(LocalPlayer player, Vec3 change) {
		return turn(frame(player, 1.0F), change);
	}

	/**
	 * The eye as the camera shows it: the eye stands along the up of the air frame, about the center of the body. The
	 * eye of vanilla stands along the up of the face.
	 */
	public static Vec3 eyePosition(Entity entity, float partialTicks, Vec3 vanillaEye) {
		Quaternionf frame = bodyFrame(entity, partialTicks);
		if (isIdentity(frame)) {
			return vanillaEye;
		}
		float halfHeight = entity.getBbHeight() / 2.0F;
		Vector3f eye = frame.transform(new Vector3f(0.0F, entity.getEyeHeight() - halfHeight, 0.0F));
		return SeamCrossing.clearEye(entity, vanillaEye, entity.getPosition(partialTicks).add(eye.x, halfHeight + eye.y, eye.z));
	}

	/** Includes the camera's crouch interpolation, cart placement and collision clearance, even between renders. */
	public static Vec3 pickEye(Entity entity, float partialTicks, Vec3 vanillaEye) {
		var camera = Minecraft.getInstance().gameRenderer.mainCamera();
		if (SeamLayout.of(entity.level()) != null && camera.entity() == entity && camera.isInitialized()) {
			return ((CameraEye) camera).vanadium$eyePosition(partialTicks);
		}
		return eyePosition(entity, partialTicks, vanillaEye);
	}

	/** Camera and targeting share direction interpolation, avoiding storage-yaw flips near vertical. */
	public static Vec3 viewLook(Entity entity, float partialTicks, Vec3 vanillaLook) {
		if (!(entity instanceof LocalPlayer player) || SeamLayout.of(entity.level()) == null) {
			return vanillaLook;
		}
		// Both endpoints are already transported by a storage handoff. Interpolate directions, so storage yaw
		// cannot flip at a pole and the removed sideways component of gravity cannot return between ticks.
		Vector3f before = look(player.yRotO, player.xRotO);
		Vector3f after = look(player.getYRot(), player.getXRot());
		Quaternionf turn = new Quaternionf().slerp(new Quaternionf().rotationTo(before, after), partialTicks);
		Vector3f shown = turn.transform(before).normalize();
		return new Vec3(shown.x, shown.y, shown.z);
	}

	/** A direction in the face frame, turned into the air frame. */
	public static Vec3 inAirFrame(LocalPlayer player, Vec3 v) {
		return turn(frame(player, 1.0F).conjugate(), v);
	}

	private static Vec3 turn(Quaternionf q, Vec3 v) {
		Vector3d turned = new Quaterniond(q).normalize().transform(new Vector3d(v.x, v.y, v.z));
		return new Vec3(turned.x, turned.y, turned.z);
	}

	/**
	 * Moves the player into the region of the next face when it flew or walked past the diagonal, the same way the server
	 * moves other entities. The server follows with the first movement in the new region, so a walker does not wait a
	 * tick for the server to move it. The last tick moves along, so the frame between the two ticks stays in place.
	 */
	private static void cross(LocalPlayer player, boolean flies) {
		SeamLayout layout = SeamLayout.of(player.level());
		if (layout == null) {
			return;
		}
		// A ridden vehicle carries the player over, as the player alone would cross.
		Entity body = player.isPassenger() ? player.getRootVehicle() : player;
		Vec3 center = body.getBoundingBox().getCenter();
		int region = SeamInteraction.regionFace(layout, center.x, center.z);
		int forced = GravityLock.forcedFace(player);
		int toFace = layout.spaceHandoff(region, center.x, center.y, center.z, GravityLock.lockFace(layout, player), 0.0);
		if (toFace < 0) {
			if (region == SeamLayout.SPACE) {
				return;
			}
			toFace = forced >= 0 ? (forced == region ? -1 : forced)
				: GravityLock.locked(player) ? -1 : layout.crossingFace(center.x, center.y, center.z, SeamCrossing.MARGIN);
			if (toFace < 0) {
				return;
			}
			toFace = layout.crossingTarget(region, toFace, center.x, center.y, center.z);
		}
		// A walker crosses by the rule of the server: far enough past the diagonal, or with ground under it in the new frame.
		if (forced < 0 && !flies && toFace != SeamLayout.SPACE && region != SeamLayout.SPACE
			&& layout.crossingFace(center.x, center.y, center.z, SeamCrossing.FORCED_MARGIN) < 0
			&& !SeamCrossing.landsOn(player.level(), body, SeamCrossing.turned(layout, body, toFace).position())) {
			return;
		}
		if (toFace == SeamLayout.SPACE) {
			((GravityEntityAccess) player).vanadium$setSpaceFace(region);
			((GravityEntityAccess) body).vanadium$setSpaceFace(region);
		}
		int[] m = layout.motion(region, toFace);
		SeamCrossing.Turned turned = SeamCrossing.turned(layout, player, toFace);
		if (body != player) {
			float yawChange = turnBody(body, m, SeamCrossing.turned(layout, body, toFace));
			if (body instanceof LivingEntity living) {
				living.yBodyRot += yawChange;
				living.yBodyRotO += yawChange;
				living.yHeadRot += yawChange;
				living.yHeadRotO += yawChange;
			}
		}
		turnPlayer(player, m, turned);
	}

	/**
	 * Turns the player into the region of the next face when the server moved the vehicle it rides and does not steer
	 * there. The vehicle then places it as its rider, after this.
	 */
	public static void carriedAcross(LocalPlayer player, int from, int to, double vehiclePivotY) {
		SeamLayout layout = SeamLayout.of(player.level());
		if (layout != null) {
			int[] m = layout.motion(from, to);
			SeamCrossing.Turned turned = SeamCrossing.turned(layout, player, to);
			// The rider stands upright about the pivot of its vehicle, as the vehicle does (ClientPacketListenerMixin).
			// About its own center it came out a few tenths of a block off the seat, and the camera swept there.
			Vec3 pivot = new Vec3(0.0, vehiclePivotY - player.getY(), 0.0);
			turned = new SeamCrossing.Turned(SeamInteraction.move(m, player.position().add(pivot)).subtract(pivot), turned.velocity(), turned.yRot(), turned.xRot());
			turnPlayer(player, m, turned);
		}
	}

	private static void turnPlayer(LocalPlayer player, int[] m, SeamCrossing.Turned turned) {
		Vector3f oldLook = turnLook(m, look(player.yRotO, player.xRotO));
		turnBody(player, m, turned);
		// The chunk cache sorts chunks into the vanilla and the seam store by this center. The server moves it only when
		// it follows the crossing, and until then the chunks of the new region would be seam chunks.
		((ClientLevel) player.level()).getChunkSource().updateViewCenter(SectionPos.blockToSectionCoord(player.getX()), SectionPos.blockToSectionCoord(player.getZ()));
		// The hand sways behind the look. It keeps the same lag behind the turned look, or it swings at the crossing.
		float yRot = player.getYRot();
		float xRot = player.getXRot();
		player.yBob = turned.yRot() - Mth.wrapDegrees(yRot - player.yBob);
		player.yBobO = turned.yRot() - Mth.wrapDegrees(yRot - player.yBobO);
		player.xBob = turned.xRot() - (xRot - player.xBob);
		player.xBobO = turned.xRot() - (xRot - player.xBobO);
		// The body and head keep their yaw relative to the look, or the model spins to catch up.
		float yawChange = turned.yRot() - yRot;
		player.yBodyRot += yawChange;
		player.yBodyRotO += yawChange;
		player.yHeadRot += yawChange;
		player.yHeadRotO += yawChange;
		player.setYRot(turned.yRot());
		player.setXRot(turned.xRot());
		player.yRotO = yaw(oldLook, turned.yRot());
		player.xRotO = pitch(oldLook);
		CAMERA.crossed(player, m);
		((TurnableAvatarState) player.avatarState()).vanadium$turn(m, player.getBbHeight() / 2.0);
	}

	/** The camera rotation that vanilla, with the roll of the Do a Barrel Roll mod, shows for a look in the face frame. */
	public static Quaternionf rolledView(float yRot, float xRot, float roll) {
		return new Quaternionf().rotationYXZ((float) Math.PI - yRot * Mth.DEG_TO_RAD, -xRot * Mth.DEG_TO_RAD, -roll * Mth.DEG_TO_RAD);
	}

	/** Where the sky and the light read the local time: the body center, which a crossing carries over exactly. */
	public static Vec3 timeFocus(Entity body, float partialTicks) {
		return body.getPosition(partialTicks).add(0.0, body.getBbHeight() / 2.0, 0.0);
	}

	/**
	 * Puts a body where the crossing turns it, with its velocity and yaw. The last positions turn along, so the frame
	 * between the two ticks stays in place. The crossing can move the body off a block (see SeamCrossing.turned); the
	 * last positions move with it, or the camera passes through that block on the way during the first tick. Returns
	 * how far the yaw of a body other than the player turned, in degrees.
	 */
	private static float turnBody(Entity body, int[] m, SeamCrossing.Turned turned) {
		double halfHeight = body.getBbHeight() / 2.0;
		Vec3 old = SeamInteraction.move(m, new Vec3(body.xo, body.yo + halfHeight, body.zo));
		Vec3 walked = SeamInteraction.move(m, new Vec3(body.xOld, body.yOld + halfHeight, body.zOld));
		Vec3 here = SeamInteraction.move(m, new Vec3(body.getX(), body.getY() + halfHeight, body.getZ()));
		body.setPos(turned.position());
		body.setDeltaMovement(turned.velocity());
		Vec3 nudge = turned.position().subtract(here.subtract(0.0, halfHeight, 0.0));
		body.xo = old.x + nudge.x;
		body.yo = old.y - halfHeight + nudge.y;
		body.zo = old.z + nudge.z;
		body.xOld = walked.x + nudge.x;
		body.yOld = walked.y - halfHeight + nudge.y;
		body.zOld = walked.z + nudge.z;
		if (body instanceof LocalPlayer) {
			return 0.0F;
		}
		float yawChange = Mth.wrapDegrees(turned.yRot() - body.getYRot());
		body.setYRot(turned.yRot());
		body.yRotO += yawChange;
		return yawChange;
	}

	static Vector3f turnLook(int[] m, Vector3f v) {
		Vec3 turned = SeamInteraction.rotate(m, new Vec3(v.x, v.y, v.z));
		return new Vector3f((float) turned.x, (float) turned.y, (float) turned.z);
	}
}
