package dev.vanadium.mixin.space;

import dev.vanadium.space.TerrainTickOrder;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.ticks.LevelChunkTicks;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(LevelChunk.class)
public abstract class ChunkTickOrderMixin {
	@Shadow @Final private LevelChunkTicks<?> blockTicks;
	@Shadow @Final private LevelChunkTicks<?> fluidTicks;
	@Shadow public abstract Level getLevel();

	@Inject(method = "registerTickContainerInLevel", at = @At("HEAD"))
	private void vanadium$beforeRegister(CallbackInfo ci) {
		vanadium$bindTickQueues();
	}

	@Inject(method = "getTicksForSerialization", at = @At("HEAD"))
	private void vanadium$beforePack(long time, CallbackInfoReturnable<ChunkAccess.PackedTicks> cir) {
		vanadium$bindTickQueues();
	}

	@Inject(method = "unpackTicks", at = @At("HEAD"))
	private void vanadium$beforeUnpack(long time, CallbackInfo ci) {
		vanadium$bindTickQueues();
	}

	@Unique private void vanadium$bindTickQueues() {
		if (!(getLevel() instanceof TerrainTickOrder.LevelClock level)) return;
		var clock = level.vanadium$tickOrder();
		if (clock == null) return;
		((TerrainTickOrder.Queue) blockTicks).vanadium$useTickOrder(clock);
		((TerrainTickOrder.Queue) fluidTicks).vanadium$useTickOrder(clock);
	}
}
