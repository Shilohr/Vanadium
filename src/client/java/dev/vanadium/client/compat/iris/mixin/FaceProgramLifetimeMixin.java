package dev.vanadium.client.compat.iris.mixin;

import com.mojang.renderpearl.backend.opengl.GlStateManager;
import dev.vanadium.client.compat.iris.IrisFaceUniforms;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GlStateManager.class)
public abstract class FaceProgramLifetimeMixin {
	@Inject(method = "glDeleteProgram", at = @At("HEAD"))
	private static void vanadium$forgetFaceUniforms(int program, CallbackInfo ci) {
		IrisFaceUniforms.onDelete(program);
	}
}
