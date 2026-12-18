package dev.vanadium.client.compat.iris.mixin;

import dev.vanadium.client.render.PlanetView;
import java.nio.file.Path;
import net.irisshaders.iris.shaderpack.ShaderPack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Binds the columns of the planet in every program of a pack as {@code vanadium_planetTex}. Iris looks up a texture of a
 * namespace each time it binds it, so the one that PlanetView registers works when it comes after the pack loads.
 */
@Mixin(value = ShaderPack.class, remap = false)
public abstract class IrisShaderPackMixin {
	@Inject(method = "readProperties", at = @At("RETURN"), cancellable = true)
	private static void vanadium$planetTexture(Path root, String name, CallbackInfoReturnable<String> cir) {
		String properties = cir.getReturnValue();
		if (properties != null && name.equals("shaders.properties")) {
			String patched = dev.vanadium.client.compat.iris.PhotonShaderPatch.patch(root.resolve(name), properties);
			boolean photon = !patched.equals(properties);
			properties = patched;
			cir.setReturnValue(properties + "\ncustomTexture.vanadium_planetTex=" + PlanetView.TEXTURE
				+ "\ncustomTexture.vanadium_planetColor=" + PlanetView.COLOR_TEXTURE
				+ "\ncustomTexture.vanadium_weatherTex=" + dev.vanadium.client.render.WeatherView.TEXTURE
				+ (photon ? "\ncustomTexture.cpMoonDepth=vanadium_worlds:moon_depth\n" : "\n"));
		}
	}
}
