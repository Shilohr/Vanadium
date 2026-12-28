package dev.vanadium.mixin.worldgen;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import dev.vanadium.worldgen.VanillaHeights;
import dev.vanadium.cube.SeamLayout;
import net.minecraft.world.level.levelgen.VerticalAnchor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Anchors at a vanilla Y in the crust take that Y on the stretched stone and deepslate of the cube. */
@Mixin(VerticalAnchor.class)
public abstract class StretchedAnchorMixin {
	@ModifyReturnValue(method = "resolveY", at = @At("RETURN"))
	private int vanadium$toLayers(int vanillaY, VerticalAnchor.Context context) {
		SeamLayout layout = VanillaHeights.layout(context);
		if (layout == null) return vanillaY;
		VerticalAnchor anchor = (VerticalAnchor) (Object) this;
		// The lowest ores count up from the top of the core even when the storage column grows deeper.
		return anchor.type() == VerticalAnchor.Type.ABOVE_BOTTOM
			? layout.surfaceY - layout.coreDepth + anchor.offset()
			: layout.storageY(VanillaHeights.vanillaY(anchor));
	}
}
