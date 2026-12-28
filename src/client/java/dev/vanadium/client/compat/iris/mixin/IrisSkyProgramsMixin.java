package dev.vanadium.client.compat.iris.mixin;

import dev.vanadium.client.compat.iris.IrisSkyPrograms;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.irisshaders.iris.pipeline.IrisRenderingPipeline;
import net.irisshaders.iris.pipeline.programs.ExtendedShader;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = IrisRenderingPipeline.class, remap = false)
public abstract class IrisSkyProgramsMixin implements IrisSkyPrograms {
	@Shadow @Final private Set<ExtendedShader> loadedShaders;
	@Unique private final Map<Identifier, ExtendedShader> vanadium$sky = new HashMap<>();

	// Register before Iris finalizes its color attachments. Iris prepares and retires these with the pack.
	@Inject(method = "<init>", at = @At(value = "FIELD", target = "Lnet/irisshaders/iris/pipeline/IrisRenderingPipeline;shaderMap:Lnet/irisshaders/iris/pipeline/programs/ShaderMap;", shift = At.Shift.AFTER, ordinal = 0))
	private void vanadium$registerSky(CallbackInfo ci) {
		for (String name : List.of("planet", "sun", "regional_clouds")) {
			var shader = IrisSkyPrograms.create((IrisRenderingPipeline) (Object) this, name);
			loadedShaders.add(shader);
			vanadium$sky.put(Identifier.fromNamespaceAndPath("vanadium_worlds", "pipeline/" + name), shader);
		}
	}

	@Override
	public @Nullable ExtendedShader vanadium$skyProgram(Identifier location) {
		return vanadium$sky.get(location);
	}
}
