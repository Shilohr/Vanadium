package dev.vanadium.client.mixin.player;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.vanadium.client.CubeFlight;
import dev.vanadium.cube.SeamLayout;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.entity.player.AvatarRenderer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Avatar;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Map;
import java.util.WeakHashMap;

/**
 * The local avatar settles onto its supporting ground, while its head follows the precise interpolated gaze.
 * Flight and retained seam transitions turn about the collision center. The camera's separately smoothed eye
 * reference must not leave the model leaning on a flat face or carry a storage-yaw offset into its model frame.
 */
@Mixin(AvatarRenderer.class)
public abstract class AvatarRendererMixin {
	/** The flight frame of each render state that shows the local player. Render thread only. */
	@Unique
	private static final Map<AvatarRenderState, Quaternionf> AIR = new WeakHashMap<>();

	@Inject(method = "extractRenderState(Lnet/minecraft/world/entity/Avatar;Lnet/minecraft/client/renderer/entity/state/AvatarRenderState;F)V", at = @At("TAIL"))
	private void vanadium$poseInAirFrame(Avatar entity, AvatarRenderState state, float partialTicks, CallbackInfo ci) {
		AIR.remove(state);
		if (!(entity instanceof LocalPlayer player) || SeamLayout.of(entity.level()) == null) {
			return;
		}
		Quaternionf air = CubeFlight.modelFrame(player, partialTicks);
		if (Math.abs(air.x) > 1.0E-6F || Math.abs(air.y) > 1.0E-6F || Math.abs(air.z) > 1.0E-6F) {
			AIR.put(state, air);
		}
		Quaternionf toAir = new Quaternionf(air).conjugate();
		Vec3 worldLook = CubeFlight.viewLook(player, partialTicks, entity.getViewVector(partialTicks));
		Vec3 look = vanadium$turn(toAir, worldLook);
		float headRot = look.horizontalDistanceSqr() > 1.0E-10
			? (float) Math.toDegrees(Math.atan2(-look.x, look.z)) : state.bodyRot;
		float headPitch = (float) Math.toDegrees(Math.atan2(-look.y, look.horizontalDistance()));
		float heading = headRot;
		if (!state.isFallFlying) {
			Vector3f screenUp = toAir.transform(CubeFlight.screenUp(player, partialTicks));
			Vec3 forward = look.scale(screenUp.y).subtract(new Vec3(screenUp).scale(look.y));
			if (forward.horizontalDistanceSqr() > 1.0E-10) {
				heading = (float) Math.toDegrees(Math.atan2(-forward.x, forward.z));
				// The smoothed model up can pass through an upward gaze. Use the equivalent over-the-pole head
				// pose instead of turning the entire torso by 180 degrees when the look's projection reverses.
				if (look.x * forward.x + look.z * forward.z < 0.0) {
					headRot = Mth.wrapDegrees(headRot + 180.0F);
					headPitch = Math.copySign(180.0F, headPitch) - headPitch;
				}
			}
		}
		float worldYaw = worldLook.horizontalDistanceSqr() > 1.0E-10
			? (float) Math.toDegrees(Math.atan2(-worldLook.x, worldLook.z))
			: Mth.rotLerp(partialTicks, player.yRotO, player.getYRot());
		// A storage handoff carries the torso's yaw lag with the look. Apply that lag about model up: projecting a
		// storage-horizontal torso discarded its turned vertical component and flipped it when crossing looking up.
		float lag = state.isFallFlying ? 0.0F : Mth.wrapDegrees(worldYaw - state.bodyRot);
		float bodyRot = heading - Math.clamp(lag, -85.0F, 85.0F);
		if (!state.isFallFlying && !player.isPassenger()) {
			// Near a viewing pole the screen's projected heading can swing back and forth between tick endpoints,
			// even while model up and gaze move smoothly. Interpolate the endpoint torso poses instead; the head
			// still follows the exact interpolated gaze below.
			bodyRot = Mth.rotLerp(partialTicks, vanadium$torsoAt(player, 0.0F), vanadium$torsoAt(player, 1.0F));
		}
		state.bodyRot = bodyRot;
		state.yRot = Mth.wrapDegrees(headRot - bodyRot);
		state.xRot = headPitch;
		if (state.isUpsideDown) {
			state.yRot = -state.yRot;
			state.xRot = -state.xRot;
		}
		// Glide banking compares two directions expressed in the same model frame.
		Vec3 movement = vanadium$turn(toAir, player.avatarState().deltaMovementOnPreviousTick().lerp(entity.getDeltaMovement(), partialTicks));
		if (movement.horizontalDistanceSqr() > 1.0E-5F && look.horizontalDistanceSqr() > 1.0E-5F) {
			double dot = movement.horizontal().normalize().dot(look.horizontal().normalize());
			double sign = movement.x * look.z - movement.z * look.x;
			state.shouldApplyFlyingYRot = true;
			state.flyingYRot = (float) (Math.signum(sign) * Math.acos(Math.min(1.0, Math.abs(dot))));
		} else {
			state.shouldApplyFlyingYRot = false;
			state.flyingYRot = 0.0F;
		}
	}

	@Unique
	private static float vanadium$torsoAt(LocalPlayer player, float partialTicks) {
		float body = Mth.rotLerp(partialTicks, player.yBodyRotO, player.yBodyRot);
		Quaternionf toAir = CubeFlight.modelFrame(player, partialTicks).conjugate();
		Vec3 worldLook = CubeFlight.viewLook(player, partialTicks, player.getViewVector(partialTicks));
		Vec3 look = vanadium$turn(toAir, worldLook);
		float heading = look.horizontalDistanceSqr() > 1.0E-10
			? (float) Math.toDegrees(Math.atan2(-look.x, look.z)) : body;
		Vector3f screenUp = toAir.transform(CubeFlight.screenUp(player, partialTicks));
		Vec3 forward = look.scale(screenUp.y).subtract(new Vec3(screenUp).scale(look.y));
		if (forward.horizontalDistanceSqr() > 1.0E-10) {
			heading = (float) Math.toDegrees(Math.atan2(-forward.x, forward.z));
		}
		float yaw = worldLook.horizontalDistanceSqr() > 1.0E-10
			? (float) Math.toDegrees(Math.atan2(-worldLook.x, worldLook.z))
			: Mth.rotLerp(partialTicks, player.yRotO, player.getYRot());
		return heading - Math.clamp(Mth.wrapDegrees(yaw - body), -85.0F, 85.0F);
	}

	@Inject(method = "setupRotations(Lnet/minecraft/client/renderer/entity/state/AvatarRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;FF)V", at = @At("HEAD"))
	private void vanadium$turnIntoAirFrame(AvatarRenderState state, PoseStack poseStack, float bodyRot, float entityScale, CallbackInfo ci) {
		Quaternionf frame = AIR.get(state);
		if (frame == null) {
			return;
		}
		// The pose is already scaled, so the collision body's center is expressed in model units.
		float center = state.boundingBoxHeight / 2.0F / entityScale;
		poseStack.rotateAround(frame, 0.0F, center, 0.0F);
	}

	@Unique
	private static Vec3 vanadium$turn(Quaternionf q, Vec3 v) {
		Vector3f turned = q.transform(new Vector3f((float) v.x, (float) v.y, (float) v.z));
		return new Vec3(turned.x, turned.y, turned.z);
	}
}
