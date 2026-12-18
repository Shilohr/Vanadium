package dev.vanadium.worldgen;

import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;

import java.util.concurrent.atomic.AtomicReference;

/**
 * The first reported storage failure in one server lifetime. A failed write can leave the I/O worker's pending
 * set before a later flush starts, so a successful flush alone cannot confirm that pre-generation was saved.
 */
public final class CubeSaveState {
	private final AtomicReference<IllegalStateException> failure = new AtomicReference<>();

	public void recordFailure(Throwable cause, RegionStorageInfo storage, ChunkPos pos) {
		this.failure.compareAndSet(null, new IllegalStateException(
			"Cannot confirm cube pre-generation save: " + storage.type() + " " + storage.dimension().identifier() + " " + pos, cause
		));
	}

	public void check() {
		IllegalStateException error = this.failure.get();
		if (error != null) {
			throw error;
		}
	}

	public interface Holder {
		CubeSaveState vanadium$saveState();
	}
}
