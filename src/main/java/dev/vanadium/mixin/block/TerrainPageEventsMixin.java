package dev.vanadium.mixin.block;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import dev.vanadium.terrain.TerrainBlockAccess;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluid;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerLevel.class)
public abstract class TerrainPageEventsMixin {
	@SuppressWarnings("unchecked")
	@Inject(method = "<init>", at = @At("RETURN"))
	private void vanadium$bindPageQueues(CallbackInfo ci) {
		var level = (ServerLevel) (Object) this;
		((TerrainBlockAccess.TickQueue<Block>) level.getBlockTicks()).vanadium$routeTicks(level, ServerLevel::getBlockTicks);
		((TerrainBlockAccess.TickQueue<Fluid>) level.getFluidTicks()).vanadium$routeTicks(level, ServerLevel::getFluidTicks);
	}

	@Inject(method = "blockEvent", at = @At("HEAD"), cancellable = true)
	private void vanadium$blockEvent(BlockPos pos, Block block, int id, int parameter, CallbackInfo ci) {
		var access = TerrainBlockAccess.redirect((ServerLevel) (Object) this, pos);
		if (access == null) return;
		if (access.owner() != null) {
			if (block instanceof PistonBaseBlock && (parameter & 7) < 6) {
				var direction = Direction.from3DDataValue(parameter & 7);
				parameter = (parameter & ~7) | access.directionToOwner(direction).get3DDataValue();
			}
			access.level().blockEvent(access.pos(), block, id, parameter);
		}
		ci.cancel();
	}

	/** Random sampling uses the raw section palette. A non-owning copy cannot get a second random tick. */
	@ModifyExpressionValue(method = "tickChunk", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/level/chunk/LevelChunkSection;getBlockState(III)Lnet/minecraft/world/level/block/state/BlockState;"))
	private BlockState vanadium$randomTickOwner(BlockState raw, @Local BlockPos pos) {
		if (!raw.isRandomlyTicking() && !raw.getFluidState().isRandomlyTicking()) return raw;
		return TerrainBlockAccess.redirect((ServerLevel) (Object) this, pos) == null ? raw : Blocks.AIR.defaultBlockState();
	}
}
