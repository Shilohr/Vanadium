package dev.vanadium.client.mixin.world;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import dev.vanadium.client.SeamClient;
import dev.vanadium.seam.SeamInteraction;
import dev.vanadium.cube.SeamLayout;
import java.util.Map;
import net.minecraft.client.Camera;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.resources.sounds.TickableSoundInstance;
import net.minecraft.client.sounds.ChannelAccess;
import net.minecraft.client.sounds.SoundEngine;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * A sound of another face region plays where that region shows from the camera. The stored position is hundreds of
 * blocks away, out of hearing. A sound that moves, such as a minecart, is moved again on each tick.
 */
@Mixin(SoundEngine.class)
public abstract class SoundEngineMixin {
	@Shadow @Final private Map<SoundInstance, ChannelAccess.ChannelHandle> instanceToChannel;
	@Unique private int vanadium$cameraFace = -1;

	@ModifyExpressionValue(method = "play", at = @At(value = "NEW", target = "(DDD)Lnet/minecraft/world/phys/Vec3;"))
	private Vec3 vanadium$playAcrossSeam(Vec3 position, @Local(argsOnly = true) SoundInstance instance) {
		return vanadium$heardAt(position, instance);
	}

	@ModifyExpressionValue(method = "tickInGameSound", at = @At(value = "NEW", target = "(DDD)Lnet/minecraft/world/phys/Vec3;"))
	private Vec3 vanadium$tickAcrossSeam(Vec3 position, @Local TickableSoundInstance instance) {
		return vanadium$heardAt(position, instance);
	}

	/**
	 * A sound that does not tick, such as a jukebox, is placed once when it starts. When the camera crosses into
	 * another face region, the old placement is hundreds of blocks away, so every sound is placed again.
	 */
	@Inject(method = "updateSource", at = @At("TAIL"))
	private void vanadium$replaceOnCrossing(Camera camera, CallbackInfo ci) {
		SeamLayout layout = SeamClient.layout;
		int face = layout == null || !camera.isInitialized() ? -1 : layout.regionOfX(Mth.floor(camera.position().x));
		if (face == this.vanadium$cameraFace) {
			return;
		}
		this.vanadium$cameraFace = face;
		this.instanceToChannel.forEach((instance, handle) -> {
			Vec3 position = vanadium$heardAt(new Vec3(instance.getX(), instance.getY(), instance.getZ()), instance);
			handle.execute(channel -> channel.setSelfPosition(position));
		});
	}

	@Unique
	private static Vec3 vanadium$heardAt(Vec3 position, SoundInstance instance) {
		// A relative sound is placed relative to the listener, not in a region.
		int[] m = instance.isRelative() ? null : SeamClient.motionToCamera(position.x, position.z);
		return m == null ? position : SeamInteraction.move(m, position);
	}
}
