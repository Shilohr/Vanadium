package dev.vanadium.mixin.block;

import dev.vanadium.terrain.TerrainBlockAccess;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Resolve before vanilla touches the requesting column; an alias read must not load its empty chunk. */
@Mixin(Level.class)
public abstract class TerrainPageBlockMixin {
	@Inject(method = "getBlockState", at = @At("HEAD"), cancellable = true)
	private void vanadium$pageBlock(BlockPos pos, CallbackInfoReturnable<BlockState> ci) {
		var access = TerrainBlockAccess.redirect((Level) (Object) this, pos);
		if (access != null) ci.setReturnValue(access.readBlock());
	}

	@Inject(method = "getFluidState", at = @At("HEAD"), cancellable = true)
	private void vanadium$pageFluid(BlockPos pos, CallbackInfoReturnable<FluidState> ci) {
		var access = TerrainBlockAccess.redirect((Level) (Object) this, pos);
		if (access != null) ci.setReturnValue(access.readFluid());
	}

	@Inject(method = "getBlockEntity", at = @At("HEAD"), cancellable = true)
	private void vanadium$pageBlockEntity(BlockPos pos, CallbackInfoReturnable<BlockEntity> ci) {
		var access = TerrainBlockAccess.redirect((Level) (Object) this, pos);
		if (access != null) ci.setReturnValue(access.readBlockEntity());
	}

	@Inject(method = "setBlock(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;II)Z",
		at = @At("HEAD"), cancellable = true)
	private void vanadium$setPageBlock(BlockPos pos, BlockState state, int flags, int limit, CallbackInfoReturnable<Boolean> ci) {
		var access = TerrainBlockAccess.redirect((Level) (Object) this, pos);
		if (access != null) ci.setReturnValue(access.writeBlock(state, flags, limit));
	}

	@Inject(method = "removeBlockEntity", at = @At("HEAD"), cancellable = true)
	private void vanadium$removePageBlockEntity(BlockPos pos, CallbackInfo ci) {
		var access = TerrainBlockAccess.redirect((Level) (Object) this, pos);
		if (access == null) return;
		if (access.owner() != null) access.level().removeBlockEntity(access.pos());
		ci.cancel();
	}

	@Inject(method = "setBlockEntity", at = @At("HEAD"), cancellable = true)
	private void vanadium$setPageBlockEntity(BlockEntity entity, CallbackInfo ci) {
		var access = TerrainBlockAccess.redirect((Level) (Object) this, entity.getBlockPos());
		if (access != null) {
			access.setBlockEntity(entity);
			ci.cancel();
		}
	}
}
