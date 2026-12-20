package dev.vanadium.space;

import dev.vanadium.migration.DurableFiles;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.ticks.SavedTick;
import org.jspecify.annotations.Nullable;

/** Orders equally due ticks across the chunks and bodies of one solar save. Delay and priority remain vanilla's. */
public final class TerrainTickOrder {
	public interface LevelClock { @Nullable TerrainTickOrder vanadium$tickOrder(); }
	public interface Queue {
		void vanadium$useTickOrder(TerrainTickOrder order);
		boolean vanadium$checkpointTicks(long time);
	}
	public interface Recorded {
		@Nullable Long vanadium$order();
		void vanadium$setOrder(long order);
	}

	private final Path root, file;
	private long next, limit;

	TerrainTickOrder(Path root) {
		this.root = root;
		file = root.resolve("vanadium/tick-order-v1");
		try {
			next = limit = Long.parseLong(Files.readString(file).strip());
			if (next < 0) throw new IOException("Negative tick order reservation: " + file);
		} catch (NoSuchFileException firstOpen) {
			// A legacy world has only vanilla's ordered lists within individual chunks.
		} catch (IOException error) { throw new UncheckedIOException(error); }
	}

	public static @Nullable TerrainTickOrder forLevel(ServerLevel level) {
		if (level.dimension() == Level.OVERWORLD && SolarWorld.draft(level) != null)
			return new TerrainTickOrder(level.getServer().getWorldPath(LevelResource.ROOT));
		var generator = level.getChunkSource().getGenerator();
		if (generator instanceof BodyChunkGenerator || generator instanceof dev.vanadium.worldgen.CubeSettings.Holder holder && holder.vanadium$planet() != null)
			return ((LevelClock) level.getServer().overworld()).vanadium$tickOrder();
		return null;
	}

	public synchronized long next() {
		reserve(next);
		return next++;
	}

	/** Vanilla's /clone and other schedulers can supply an order beyond the last one we issued. */
	public synchronized void observe(long order) {
		if (order < next) return;
		reserve(order);
		next = order + 1;
	}

	private void reserve(long order) {
		if (order < limit) return;
		// Commit the high-water mark before issuing any number in the range. A stopped server
		// can leave a gap; an older unloaded chunk can never compare after newly scheduled work.
		long end = Math.addExact(order, 1L << 20);
		try {
			DurableFiles.publish(root, file, Long.toString(end).getBytes(StandardCharsets.US_ASCII));
			limit = end;
		} catch (IOException error) { throw new UncheckedIOException(error); }
	}

	public static Recorded record(SavedTick<?> tick) { return (Recorded) (Object) tick; }

	static <T> SavedTick<T> relocate(SavedTick<T> tick, BlockPos pos, int delay) {
		var result = new SavedTick<>(tick.type(), pos.immutable(), delay, tick.priority());
		Long order = record(tick).vanadium$order();
		if (order != null) record(result).vanadium$setOrder(order);
		return result;
	}
}
