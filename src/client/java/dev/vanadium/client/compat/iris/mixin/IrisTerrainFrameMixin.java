package dev.vanadium.client.compat.iris.mixin;

import dev.vanadium.client.compat.iris.IrisFaceUniforms;
import io.github.douira.glsl_transformer.ast.node.TranslationUnit;
import io.github.douira.glsl_transformer.ast.query.Root;
import io.github.douira.glsl_transformer.ast.transform.ASTParser;
import net.irisshaders.iris.pipeline.transform.parameter.SodiumParameters;
import net.irisshaders.iris.pipeline.transform.transformer.SodiumCoreTransformer;
import net.irisshaders.iris.pipeline.transform.transformer.SodiumTransformer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = {SodiumTransformer.class, SodiumCoreTransformer.class}, remap = false)
public abstract class IrisTerrainFrameMixin {
	@Inject(method = "transform", at = @At("RETURN"))
	private static void vanadium$faceFrame(ASTParser parser, TranslationUnit tree, Root root, SodiumParameters parameters, CallbackInfo ci) {
		IrisFaceUniforms.transform(parser, tree, root);
	}
}
