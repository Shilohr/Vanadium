package dev.vanadium.mixin.tracking;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.util.thread.BlockableEventLoop;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Queue;

@Mixin(ChunkMap.class)
public interface ChunkMapAccessor {
	@org.spongepowered.asm.mixin.gen.Invoker("readChunk")
	java.util.concurrent.CompletableFuture<java.util.Optional<net.minecraft.nbt.CompoundTag>> vanadium$readChunk(net.minecraft.world.level.ChunkPos pos);

	@Accessor("mainThreadExecutor")
	BlockableEventLoop<Runnable> vanadium$mainThreadExecutor();

	@Accessor("visibleChunkMap")
	Long2ObjectLinkedOpenHashMap<ChunkHolder> vanadium$visibleChunkMap();

	@Accessor("pendingUnloads")
	Long2ObjectLinkedOpenHashMap<ChunkHolder> vanadium$pendingUnloads();

	@Accessor("unloadQueue")
	Queue<Runnable> vanadium$unloadQueue();

	@Accessor("toDrop")
	LongSet vanadium$toDrop();
}
