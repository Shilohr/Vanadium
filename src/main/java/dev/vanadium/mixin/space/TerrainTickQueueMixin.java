package dev.vanadium.mixin.space;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.vanadium.space.TerrainTickOrder;
import net.minecraft.world.ticks.LevelChunkTicks;
import net.minecraft.world.ticks.SavedTick;
import net.minecraft.world.ticks.ScheduledTick;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(LevelChunkTicks.class)
public abstract class TerrainTickQueueMixin<T> implements TerrainTickOrder.Queue {
	@Shadow public abstract @Nullable ScheduledTick<T> peek();
	@Unique private @Nullable TerrainTickOrder vanadium$clock;
	@Unique private boolean vanadium$changed;
	@Unique private long vanadium$lastSaveTime = Long.MIN_VALUE;
	@Override public void vanadium$useTickOrder(TerrainTickOrder clock) { vanadium$clock = clock; }

	@Override public boolean vanadium$checkpointTicks(long time) {
		if (vanadium$clock == null) return false;
		// Packed, never-activated ticks keep a constant delay. A live deadline's serialized delay
		// changes with game time even when nothing marks the chunk's blocks dirty.
		boolean needsSave = vanadium$changed || (time != vanadium$lastSaveTime && peek() != null);
		vanadium$lastSaveTime = time;
		vanadium$changed = false;
		return needsSave;
	}

	@Inject(method = "scheduleUnchecked", at = @At("HEAD"))
	private void vanadium$added(ScheduledTick<T> tick, CallbackInfo ci) {
		if (vanadium$clock != null) {
			vanadium$clock.observe(tick.subTickOrder());
			vanadium$changed = true;
		}
	}

	@Inject(method = "poll", at = @At("RETURN"))
	private void vanadium$consumed(CallbackInfoReturnable<ScheduledTick<T>> cir) {
		if (vanadium$clock != null && cir.getReturnValue() != null) vanadium$changed = true;
	}

	@Inject(method = "removeIf", at = @At(value = "INVOKE", target = "Ljava/util/Iterator;remove()V"))
	private void vanadium$removed(CallbackInfo ci) {
		if (vanadium$clock != null) vanadium$changed = true;
	}

	@WrapOperation(method = "pack", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/ticks/ScheduledTick;toSavedTick(J)Lnet/minecraft/world/ticks/SavedTick;"))
	private SavedTick<T> vanadium$packOrder(ScheduledTick<T> live, long time, Operation<SavedTick<T>> original) {
		var saved = original.call(live, time);
		if (vanadium$clock != null) {
			vanadium$clock.observe(live.subTickOrder());
			TerrainTickOrder.record(saved).vanadium$setOrder(live.subTickOrder());
		}
		return saved;
	}

	@WrapOperation(method = "unpack", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/ticks/SavedTick;unpack(JJ)Lnet/minecraft/world/ticks/ScheduledTick;"))
	private ScheduledTick<T> vanadium$restoreOrder(SavedTick<T> saved, long time, long fallback, Operation<ScheduledTick<T>> original) {
		Long order = TerrainTickOrder.record(saved).vanadium$order();
		if (vanadium$clock != null && order != null) return original.call(saved, time, order.longValue());
		return original.call(saved, time, fallback);
	}
}
