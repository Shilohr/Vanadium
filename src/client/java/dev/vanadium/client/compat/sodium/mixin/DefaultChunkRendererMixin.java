package dev.vanadium.client.compat.sodium.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import dev.vanadium.client.SeamClient;
import dev.vanadium.client.compat.iris.CubeShaderPatch;
import dev.vanadium.client.compat.sodium.FaceLightBlend;
import net.caffeinemc.mods.sodium.client.render.chunk.DefaultChunkRenderer;
import net.caffeinemc.mods.sodium.client.render.viewport.CameraTransform;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(value = DefaultChunkRenderer.class, remap = false)
public abstract class DefaultChunkRendererMixin {
	/** Right after the lightmap of the face, binds what the patched terrain shader blends it with. */
	@WrapOperation(
		method = "render",
		at = @At(value = "INVOKE", target = "Lcom/mojang/renderpearl/api/commands/RenderPass;setUniform(Ljava/lang/String;Lcom/mojang/renderpearl/api/textures/GpuTextureView;Lcom/mojang/renderpearl/api/textures/GpuSampler;)V")
	)
	private void vanadium$blendLight(
		RenderPass pass, String name, GpuTextureView view, GpuSampler sampler, Operation<Void> original, @Local(argsOnly = true) CameraTransform camera
	) {
		original.call(pass, name, view, sampler);
		// The light group always holds the extra slots, so they must be bound even when a shader pack draws, which does
		// its own light. Then they hold neutral values.
		if ("u_LightTex".equals(name)) {
			FaceLightBlend.bind(pass, view, sampler, camera.x, camera.y, camera.z, !(SeamClient.IRIS && CubeShaderPatch.packInUse()));
		}
	}
}
