package dev.vanadium.client.compat.iris.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.mojang.renderpearl.frontend.FrontendRenderPipeline;
import dev.vanadium.client.compat.iris.IrisSkyPrograms;
import net.irisshaders.iris.mixinterface.FrontendRenderPipelineAccess;
import net.irisshaders.iris.pipeline.IrisRenderingPipeline;
import net.irisshaders.iris.pipeline.WorldRenderPass;
import net.irisshaders.iris.targets.WorldRenderTargets.Phase;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(value = WorldRenderPass.class, remap = false)
public abstract class IrisWorldRenderPassMixin {
	@Shadow @Final private IrisRenderingPipeline iris;
	@Shadow @Final private Phase phase;

	@ModifyReturnValue(method = "overridePipeline", at = @At("RETURN"))
	private @Nullable FrontendRenderPipeline vanadium$sky(@Nullable FrontendRenderPipeline mapped, FrontendRenderPipeline pipeline) {
		if (mapped != null || phase != Phase.OPAQUE) return mapped;
		var source = ((FrontendRenderPipelineAccess) (Object) pipeline).iris$getSource();
		if (source == null) return null;
		var shader = ((IrisSkyPrograms) iris).vanadium$skyProgram(source.getLocation());
		return shader == null ? null : shader.override(source, pipeline);
	}
}
