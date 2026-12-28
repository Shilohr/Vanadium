package dev.vanadium.worldgen;

import dev.vanadium.cube.SeamLayout;
import dev.vanadium.mixin.worldgen.TrapezoidHeightAccessor;
import dev.vanadium.mixin.worldgen.UniformHeightAccessor;
import net.minecraft.world.level.levelgen.VerticalAnchor;
import net.minecraft.world.level.levelgen.heightproviders.HeightProvider;
import org.jspecify.annotations.Nullable;

/**
 * Heights for the overworld cube. Vanilla data places ores, carvers and structures with anchors for a column from -64 to
 * 319. On the cube each anchor resolves straight to storage: one above the bottom counts from the top of the core, and
 * any other takes its vanilla Y through {@link SeamLayout#storageY}, which stretches the stone and the deepslate to the
 * layers of the cube.
 */
public interface VanillaHeights {
	int MIN_Y = -64;
	int TOP_Y = 319;
	int SEA_LEVEL = 63;

	/** Implemented on {@link VerticalAnchor.Context}: the overworld cube of its generator, or null. */
	@Nullable SeamLayout vanadium$layout();

	void vanadium$setLayout(@Nullable SeamLayout layout);

	static @Nullable SeamLayout layout(VerticalAnchor.Context context) {
		return ((VanillaHeights) (Object) context).vanadium$layout();
	}

	/**
	 * Blocks of storage per block of vanilla over the range of a height provider: 1 off the cube and for providers that
	 * are not a range between two anchors.
	 */
	static float stretch(HeightProvider provider, VerticalAnchor.Context context) {
		if (layout(context) == null) {
			return 1.0F;
		}
		VerticalAnchor min;
		VerticalAnchor max;
		if (provider instanceof UniformHeightAccessor uniform) {
			min = uniform.vanadium$min();
			max = uniform.vanadium$max();
		} else if (provider instanceof TrapezoidHeightAccessor trapezoid) {
			min = trapezoid.vanadium$min();
			max = trapezoid.vanadium$max();
		} else {
			return 1.0F;
		}
		int vanillaMin = vanillaY(min);
		int vanillaMax = vanillaY(max);
		if (vanillaMax <= vanillaMin) {
			return 1.0F;
		}
		int span = max.resolveY(context) - min.resolveY(context);
		return span <= 0 ? 1.0F : (float) span / (vanillaMax - vanillaMin);
	}

	static int vanillaY(VerticalAnchor anchor) {
		return switch (anchor.type()) {
			case ABSOLUTE -> anchor.offset();
			case ABOVE_BOTTOM -> MIN_Y + anchor.offset();
			case BELOW_TOP -> TOP_Y - anchor.offset();
			case RELATIVE_TO_SEA_LEVEL -> SEA_LEVEL + anchor.offset();
		};
	}
}
