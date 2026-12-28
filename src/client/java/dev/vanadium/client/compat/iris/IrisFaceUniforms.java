package dev.vanadium.client.compat.iris;

import io.github.douira.glsl_transformer.ast.node.TranslationUnit;
import io.github.douira.glsl_transformer.ast.node.declaration.TypeAndInitDeclaration;
import io.github.douira.glsl_transformer.ast.node.expression.ReferenceExpression;
import io.github.douira.glsl_transformer.ast.node.type.qualifier.StorageQualifier.StorageType;
import io.github.douira.glsl_transformer.ast.query.Root;
import io.github.douira.glsl_transformer.ast.transform.ASTInjectionPoint;
import io.github.douira.glsl_transformer.ast.transform.ASTParser;
import net.irisshaders.iris.pipeline.transform.Glsl;
import org.jspecify.annotations.Nullable;

/**
 * Iris shares a single frame buffer across terrain, shadows and post-processing. Read that frame through the
 * transform bound for this Sodium draw. The camera face binds identity and subsequent passes keep the original
 * frame. Iris already derives the normal matrix from Sodium's folded model view.
 */
public final class IrisFaceUniforms {
	private IrisFaceUniforms() {}

	public static void transform(ASTParser parser, TranslationUnit tree, Root root) {
		boolean used = false;
		for (var declaration : root.nodeIndex.getStream(TypeAndInitDeclaration.class).toList()) {
			if (!Glsl.hasStorage(declaration.getType().getTypeQualifier(), StorageType.UNIFORM)) continue;
			for (var member : declaration.getMembers()) {
				String name = member.getName().getName();
				String folded = expression(name);
				if (folded == null) continue;
				// A pack can also use a uniform's name for a function parameter, e.g. light_dir in Photon.
				for (var id : root.identifierIndex.getStream(name).toList()) {
					if (id.getParent() instanceof ReferenceExpression ref && !Glsl.isShadowed(ref, name)) {
						ref.replaceByAndDelete(parser.parseExpression(root, folded));
						used = true;
					}
				}
			}
		}
		if (used) {
			tree.parseAndInjectNode(parser, ASTInjectionPoint.BEFORE_DECLARATIONS,
				"layout(std140) uniform VanadiumLightBlend { mat4 vanadium_motion; };");
		}
	}

	/** Storage positions satisfy p_camera = R p_face + t. Scene matrices and directions use only R. */
	private static @Nullable String expression(String name) {
		return switch (name) {
			case "gbufferModelView", "gbufferPreviousModelView", "shadowModelView", "cpPlanetFromScene", "cpMoonFromScene" ->
				"(" + name + " * mat4(mat3(vanadium_motion)))";
			case "gbufferModelViewInverse", "shadowModelViewInverse" ->
				"(transpose(mat4(mat3(vanadium_motion))) * " + name + ")";
			case "cameraPosition", "previousCameraPosition" ->
				"(transpose(mat3(vanadium_motion)) * (" + name + " - vanadium_motion[3].xyz))";
			case "light_dir", "sun_dir", "moon_dir" -> "(transpose(mat3(vanadium_motion)) * " + name + ")";
			case "vanadium_faceTurn" -> "mat3(vanadium_motion)";
			default -> null;
		};
	}
}
