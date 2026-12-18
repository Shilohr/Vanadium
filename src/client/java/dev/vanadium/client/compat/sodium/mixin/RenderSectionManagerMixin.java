package dev.vanadium.client.compat.sodium.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.vanadium.client.SeamClient;
import net.caffeinemc.mods.sodium.client.render.chunk.RenderSectionManager;
import net.caffeinemc.mods.sodium.client.render.chunk.occlusion.AsyncCameraTimingControl;
import net.minecraft.client.Camera;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Sodium draws a frame without occlusion culling when the camera moves more than 32 blocks in one frame, and returns to
 * culling below 20. It reads the step from the camera, whose storage position jumps from one face region to the next at
 * an edge. Each manager measures the step from the camera position in the frame of its own face, which moves
 * continuously across an edge. Thresholds are those of {@link AsyncCameraTimingControl}.
 */
@Mixin(RenderSectionManager.class)
public abstract class RenderSectionManagerMixin {
	@Shadow private Vector3dc cameraPosition;
	@Unique private Vector3d vanadium$previous;
	@Unique private boolean vanadium$sync;

	@WrapOperation(method = "finalizeRenderLists", at = @At(value = "INVOKE",
		target = "Lnet/caffeinemc/mods/sodium/client/render/chunk/occlusion/AsyncCameraTimingControl;getShouldRenderSync(Lnet/minecraft/client/Camera;)Z"))
	private boolean vanadium$stepInFaceFrame(AsyncCameraTimingControl control, Camera camera, Operation<Boolean> original) {
		if (SeamClient.layout == null || this.cameraPosition == null) {
			return original.call(control, camera);
		}
		Vector3d now = new Vector3d(this.cameraPosition);
		if (this.vanadium$previous == null) {
			this.vanadium$previous = now;
		}
		double step = Math.max(Math.abs(now.x - this.vanadium$previous.x),
			Math.max(Math.abs(now.y - this.vanadium$previous.y), Math.abs(now.z - this.vanadium$previous.z)));
		if (this.vanadium$sync && step <= 20.0) {
			this.vanadium$sync = false;
		}
		if (!this.vanadium$sync && step >= 32.0) {
			this.vanadium$sync = true;
		}
		this.vanadium$previous = now;
		return this.vanadium$sync;
	}
}
