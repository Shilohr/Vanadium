package dev.vanadium.mixin.space;

import dev.vanadium.space.TerrainBlockReferences;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.world.entity.animal.bee.Bee;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Keep an unreachable flower dormant when a previously stored bee is released. */
@Mixin(Bee.class)
public abstract class BeeFlowerMixin {
	@Shadow private BlockPos savedFlowerPos;
	@Shadow private BlockPos hivePos;
	@Unique private GlobalPos vanadium$remoteFlower;
	@Unique private GlobalPos vanadium$remoteHive;

	@Inject(method = "readAdditionalSaveData", at = @At("RETURN"))
	private void vanadium$readFlower(ValueInput input, CallbackInfo ci) {
		vanadium$remoteFlower = savedFlowerPos == null ? input.read(TerrainBlockReferences.REMOTE_FLOWER, GlobalPos.CODEC).orElse(null) : null;
		vanadium$remoteHive = hivePos == null ? input.read(TerrainBlockReferences.REMOTE_HIVE, GlobalPos.CODEC).orElse(null) : null;
	}

	@Inject(method = "setSavedFlowerPos", at = @At("HEAD"))
	private void vanadium$replaceFlower(BlockPos flower, CallbackInfo ci) {
		if (flower != null) vanadium$remoteFlower = null;
	}

	@Inject(method = "setHivePos", at = @At("HEAD"))
	private void vanadium$replaceHive(BlockPos hive, CallbackInfo ci) {
		if (hive != null) vanadium$remoteHive = null;
	}

	@Inject(method = "addAdditionalSaveData", at = @At("RETURN"))
	private void vanadium$writeFlower(ValueOutput output, CallbackInfo ci) {
		if (savedFlowerPos == null) output.storeNullable(TerrainBlockReferences.REMOTE_FLOWER, GlobalPos.CODEC, vanadium$remoteFlower);
		if (hivePos == null) output.storeNullable(TerrainBlockReferences.REMOTE_HIVE, GlobalPos.CODEC, vanadium$remoteHive);
	}
}
