package dev.vanadium.mixin.space;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.vanadium.space.RetirementWrites;
import dev.vanadium.space.SolarWorld;
import dev.vanadium.space.TerrainTickOrder;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.storage.SerializableChunkData;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ChunkMap.class)
public abstract class ChunkRetirementSaveMixin implements RetirementWrites.Access {
	@Shadow @Final private ServerLevel level;
	@Unique private final RetirementWrites vanadium$writes = new RetirementWrites();
	@Override public RetirementWrites vanadium$retirementWrites() { return vanadium$writes; }

	@WrapOperation(method = "save", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/chunk/ChunkAccess;tryMarkSaved()Z"))
	private boolean vanadium$includeTickChanges(ChunkAccess chunk, Operation<Boolean> original) {
		boolean dirty = original.call(chunk);
		if (!(chunk instanceof LevelChunk full)) return dirty;
		long now = level.getGameTime();
		boolean blocks = ((TerrainTickOrder.Queue) full.getBlockTicks()).vanadium$checkpointTicks(now);
		boolean fluids = ((TerrainTickOrder.Queue) full.getFluidTicks()).vanadium$checkpointTicks(now);
		return dirty || blocks || fluids;
	}

	@WrapOperation(method = "save", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/server/level/ChunkMap;write(Lnet/minecraft/world/level/ChunkPos;Ljava/util/function/Supplier;)Ljava/util/concurrent/CompletableFuture;"))
	private CompletableFuture<Void> vanadium$trackChunk(ChunkMap map, ChunkPos pos, Supplier<CompoundTag> image,
			Operation<CompletableFuture<Void>> original) {
		var write = original.call(map, pos, image);
		if (SolarWorld.of(level.getServer()) != null) vanadium$writes.submitted(pos, image, write);
		return write;
	}

	@Inject(method = "save", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/server/MinecraftServer;reportChunkSaveFailure(Ljava/lang/Throwable;Lnet/minecraft/world/level/chunk/storage/RegionStorageInfo;Lnet/minecraft/world/level/ChunkPos;)V"))
	private void vanadium$retainFailedSerialization(ChunkAccess chunk, CallbackInfoReturnable<Boolean> cir) {
		if (SolarWorld.of(level.getServer()) != null)
			vanadium$writes.serializationFailed(chunk.getPos(), () -> SerializableChunkData.copyOf(level, chunk).write());
	}
}
