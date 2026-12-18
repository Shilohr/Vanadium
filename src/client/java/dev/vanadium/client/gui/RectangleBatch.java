package dev.vanadium.client.gui;

import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.state.gui.ColoredRectangleRenderState;
import net.minecraft.client.renderer.state.gui.GuiElementRenderState;
import org.joml.Matrix3x2f;
import org.joml.Matrix3x2fc;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/** Ordered translucent rectangles in one overlap layer, regardless of marker density. */
final class RectangleBatch {
	private record Rect(int left, int top, int right, int bottom, int color) {}
	private final List<Rect> rectangles = new ArrayList<>();

	void fill(int left, int top, int right, int bottom, int color) {
		if (right > left && bottom > top) rectangles.add(new Rect(left, top, right, bottom, color));
	}

	void submit(GuiGraphicsExtractor graphics) {
		var state = state(graphics.pose(), graphics.scissorStack.peek());
		if (state != null) graphics.guiRenderState.addGuiElement(state);
	}

	@Nullable GuiElementRenderState state(Matrix3x2fc transform, @Nullable ScreenRectangle scissor) {
		if (rectangles.isEmpty()) return null;
		var pose = new Matrix3x2f(transform);
		int left = Integer.MAX_VALUE, top = Integer.MAX_VALUE, right = Integer.MIN_VALUE, bottom = Integer.MIN_VALUE;
		for (var rectangle : rectangles) {
			left = Math.min(left, rectangle.left); top = Math.min(top, rectangle.top);
			right = Math.max(right, rectangle.right); bottom = Math.max(bottom, rectangle.bottom);
		}
		var bounds = new ScreenRectangle(left, top, right - left, bottom - top).transformMaxBounds(pose);
		if (scissor != null) bounds = bounds.intersection(scissor);
		if (bounds == null) return null;
		return new Geometry(pose, List.copyOf(rectangles), scissor, bounds);
	}

	private record Geometry(Matrix3x2fc pose, List<Rect> rectangles, @Nullable ScreenRectangle scissorArea,
			ScreenRectangle bounds) implements GuiElementRenderState {
		@Override public RenderPipeline pipeline() { return RenderPipelines.GUI; }
		@Override public TextureSetup textureSetup() { return TextureSetup.noTexture(); }
		@Override public void buildVertices(VertexConsumer vertices) {
			// Preserve vanilla winding, draw order and alpha blending inside the single submission.
			for (var r : rectangles) new ColoredRectangleRenderState(pipeline(), textureSetup(), pose,
				r.left, r.top, r.right, r.bottom, r.color, r.color, scissorArea).buildVertices(vertices);
		}
	}
}
