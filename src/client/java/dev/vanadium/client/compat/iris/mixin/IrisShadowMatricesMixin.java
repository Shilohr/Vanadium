package dev.vanadium.client.compat.iris.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.vanadium.client.render.CubeSky;
import dev.vanadium.client.compat.iris.CubeShaderPatch;
import net.irisshaders.iris.shadows.ShadowMatrices;
import net.irisshaders.iris.uniforms.CelestialUniforms;
import org.joml.Matrix3f;
import org.joml.Vector3f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Looks the shadow camera along the real direction of the sun or moon, with the axis of the sun as the up of the shadow map. */
@Mixin(value = ShadowMatrices.class, remap = false)
public abstract class IrisShadowMatricesMixin {
	@Inject(method = "createBaselineModelViewMatrix", at = @At("HEAD"), cancellable = true)
	private static void vanadium$lookAlongSun(PoseStack target, float shadowAngle, float sunPathRotation, float nearPlane, float farPlane, CallbackInfo ci) {
		// Both the shadow camera and the pack uniforms follow the physical light directions.
		Matrix3f celestial = CubeSky.celestial();
		if (celestial == null) {
			return;
		}
		// The moon has its own orbit; construct a right-handed camera around the selected light.
		float light = CubeShaderPatch.active() ? CubeSky.shadowLightSign() : CelestialUniforms.isDay() ? 1.0F : -1.0F;
		Vector3f sun = CubeShaderPatch.active() ? CubeSky.shadowDirection() : light > 0 ? celestial.getColumn(1, new Vector3f())
			: dev.vanadium.client.render.CelestialView.moonDirection();
		Vector3f axis = celestial.getColumn(2, new Vector3f());
		Vector3f side = sun.cross(axis, new Vector3f()).normalize();
		axis = side.cross(sun, new Vector3f()).normalize();
		// The rows turn the world so that the sun is the +Z of the shadow camera. Axis, side and sun are a right-handed frame.
		Matrix3f turn = new Matrix3f(axis.x, side.x, sun.x, axis.y, side.y, sun.y, axis.z, side.z, sun.z);
		target.last().pose().identity().set(turn);
		target.last().normal().set(turn);
		ci.cancel();
	}
}
