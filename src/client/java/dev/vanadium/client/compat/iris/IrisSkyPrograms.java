package dev.vanadium.client.compat.iris;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.irisshaders.iris.gl.blending.AlphaTests;
import net.irisshaders.iris.gl.state.ShaderAttributeInputs;
import net.irisshaders.iris.pipeline.IrisRenderingPipeline;
import net.irisshaders.iris.pipeline.programs.ExtendedShader;
import net.irisshaders.iris.pipeline.programs.ShaderKey;
import net.irisshaders.iris.pipeline.transform.PatchShaderType;
import net.irisshaders.iris.shaderpack.preprocessor.JcppProcessor;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;

/** Iris skips unmapped world draws. Give the finite sky meshes their own programs in the pack's sky pass. */
public interface IrisSkyPrograms {
	@Nullable ExtendedShader vanadium$skyProgram(Identifier location);

	static ExtendedShader create(IrisRenderingPipeline pipeline, String name) {
		var format = name.equals("sun") ? DefaultVertexFormat.POSITION : DefaultVertexFormat.POSITION_COLOR;
		var inputs = new ShaderAttributeInputs(format, true, false, false, false, false);
		return new ExtendedShader(pipeline, "vanadium_" + name, Map.of(
			PatchShaderType.VERTEX, source(name + ".vsh"),
			PatchShaderType.FRAGMENT, source(name + ".fsh")
		), null, new int[] {0}, null, AlphaTests.OFF, inputs, format, ShaderKey.SKY_BASIC);
	}

	// Use the same Projection and DynamicTransforms blocks and the same surface detail as the native draw.
	private static String source(String file) {
		String source = PhotonShaderPatch.shader("core/" + file);
		String expanded = Pattern.compile("#include <([^:]+):([^>]+)>").matcher(source).replaceAll(match -> {
			var id = Identifier.fromNamespaceAndPath(match.group(1), "shaders/include/" + match.group(2));
			try (var stream = Minecraft.getInstance().getResourceManager().open(id)) {
				return Matcher.quoteReplacement(new String(stream.readAllBytes(), StandardCharsets.UTF_8));
			} catch (IOException e) {
				throw new UncheckedIOException(e);
			}
		});
		return JcppProcessor.glslPreprocessSource(expanded, List.of());
	}
}
