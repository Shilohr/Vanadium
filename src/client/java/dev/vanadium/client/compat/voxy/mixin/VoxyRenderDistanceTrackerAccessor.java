package dev.vanadium.client.compat.voxy.mixin;

import java.util.function.LongConsumer;
import me.cortex.voxy.client.core.rendering.RenderDistanceTracker;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(value = RenderDistanceTracker.class, remap = false)
public interface VoxyRenderDistanceTrackerAccessor {
	@Accessor("addTopLevelNode")
	LongConsumer vanadium$add();

	@Accessor("removeTopLevelNode")
	LongConsumer vanadium$remove();

	@Accessor("processRate")
	int vanadium$processRate();

	@Accessor("minSec")
	int vanadium$minSec();

	@Accessor("maxSec")
	int vanadium$maxSec();

	@Accessor("renderDistance")
	int vanadium$renderDistance();
}
