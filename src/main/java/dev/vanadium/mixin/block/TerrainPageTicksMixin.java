package dev.vanadium.mixin.block;

import dev.vanadium.terrain.TerrainBlockAccess;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.ticks.LevelTicks;
import net.minecraft.world.ticks.ScheduledTick;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import java.util.function.Function;

/** Enqueue and probe the same owner. A FULL read registers its queue without giving it a ticking ticket. */
@Mixin(LevelTicks.class)
public abstract class TerrainPageTicksMixin<T> implements TerrainBlockAccess.TickQueue<T> {
	@Unique private ServerLevel vanadium$level;
	@Unique private Function<ServerLevel, LevelTicks<T>> vanadium$queue;

	@Override public void vanadium$routeTicks(ServerLevel source, Function<ServerLevel, LevelTicks<T>> queue) {
		vanadium$level = source;
		vanadium$queue = queue;
	}

	@Inject(method = "schedule", at = @At("HEAD"), cancellable = true)
	private void vanadium$schedule(ScheduledTick<T> tick, CallbackInfo ci) {
		var access = TerrainBlockAccess.redirect(vanadium$level, tick.pos());
		if (access == null) return;
		if (access.owner() != null) {
			access.level().getChunk(access.pos());
			long time = tick.triggerTick();
			if (access.level() != vanadium$level)
				time = Math.addExact(access.level().getGameTime(), Math.subtractExact(time, vanadium$level.getGameTime()));
			vanadium$queue.apply(access.level()).schedule(new ScheduledTick<>(tick.type(), access.pos(), time,
				tick.priority(), tick.subTickOrder()));
		}
		ci.cancel();
	}

	@Inject(method = "hasScheduledTick", at = @At("HEAD"), cancellable = true)
	private void vanadium$hasScheduled(BlockPos pos, T type, CallbackInfoReturnable<Boolean> ci) {
		var access = TerrainBlockAccess.redirect(vanadium$level, pos);
		if (access != null) ci.setReturnValue(access.owner() != null && vanadium$queue.apply(access.level()).hasScheduledTick(access.pos(), type));
	}

	@Inject(method = "willTickThisTick", at = @At("HEAD"), cancellable = true)
	private void vanadium$willTick(BlockPos pos, T type, CallbackInfoReturnable<Boolean> ci) {
		var access = TerrainBlockAccess.redirect(vanadium$level, pos);
		if (access != null) ci.setReturnValue(access.owner() != null && vanadium$queue.apply(access.level()).willTickThisTick(access.pos(), type));
	}
}
