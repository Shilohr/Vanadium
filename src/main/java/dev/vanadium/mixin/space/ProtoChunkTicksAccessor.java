package dev.vanadium.mixin.space;

import net.minecraft.world.ticks.ProtoChunkTicks;
import net.minecraft.world.ticks.SavedTick;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** The public worldgen scheduler replaces every delay with zero; inheritance must retain it. */
@Mixin(ProtoChunkTicks.class)
public interface ProtoChunkTicksAccessor<T> {
	@Invoker("schedule")
	void vanadium$scheduleSaved(SavedTick<T> tick);
}
