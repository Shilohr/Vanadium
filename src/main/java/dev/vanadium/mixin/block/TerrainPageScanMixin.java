package dev.vanadium.mixin.block;

import dev.vanadium.terrain.TerrainBlockAccess;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.blockscan.BlockScanUtils;
import net.minecraft.world.level.blockscan.BlockStateConsumer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.function.Predicate;

/** A raw palette cannot exclude a match in another page. Both predicate and consumer see the requesting frame. */
@Mixin(BlockScanUtils.class)
public abstract class TerrainPageScanMixin {
	@Inject(method = "sectionBasedScan", at = @At("HEAD"), cancellable = true)
	private static void vanadium$scanPage(LevelReader reader, int x0, int y0, int z0, int x1, int y1, int z1,
			Predicate<BlockState> filter, BlockStateConsumer consumer, CallbackInfoReturnable<Boolean> ci) {
		if (!(reader instanceof ServerLevel level)) return;
		var storage = TerrainBlockAccess.bindings(level);
		if (storage == null) return;
		var frame = storage.pageFrameAt(level.dimension(), new BlockPos(x0, y0, z0));
		if (frame == null || frame != storage.pageFrameAt(level.dimension(), new BlockPos(x1, y1, z1))) return;
		// Match vanilla's section order and its Y, Z, X order within a section, including early abort.
		var cursor = new BlockPos.MutableBlockPos();
		for (int cx = x0 >> 4; cx <= x1 >> 4; cx++) {
			for (int cz = z0 >> 4; cz <= z1 >> 4; cz++) {
				for (int cy = y0 >> 4; cy <= y1 >> 4; cy++) {
					if (vanadium$scanSection(level, filter, consumer, cursor,
							Math.max(x0, cx << 4), Math.max(y0, cy << 4), Math.max(z0, cz << 4),
							Math.min(x1, (cx << 4) + 15), Math.min(y1, (cy << 4) + 15), Math.min(z1, (cz << 4) + 15))) {
						ci.setReturnValue(true);
						return;
					}
				}
			}
		}
		ci.setReturnValue(false);
	}

	@Unique
	private static boolean vanadium$scanSection(ServerLevel level, Predicate<BlockState> filter, BlockStateConsumer consumer,
			BlockPos.MutableBlockPos cursor, int x0, int y0, int z0, int x1, int y1, int z1) {
		for (int y = y0; y <= y1; y++) {
			for (int z = z0; z <= z1; z++) {
				for (int x = x0; x <= x1; x++) {
					cursor.set(x, y, z);
					var state = level.getBlockState(cursor);
					if (filter.test(state) && consumer.apply(cursor, state).shouldAbort()) return true;
				}
			}
		}
		return false;
	}
}
