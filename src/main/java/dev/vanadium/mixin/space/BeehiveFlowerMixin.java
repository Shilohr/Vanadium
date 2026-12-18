package dev.vanadium.mixin.space;

import dev.vanadium.space.TerrainBlockReferences;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.world.level.block.entity.BeehiveBlockEntity;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(BeehiveBlockEntity.class)
public abstract class BeehiveFlowerMixin {
	@Shadow private BlockPos savedFlowerPos;
	@Unique private GlobalPos vanadium$remoteFlower;

	@Inject(method = "loadAdditional", at = @At("RETURN"))
	private void vanadium$readFlower(ValueInput input, CallbackInfo ci) {
		vanadium$remoteFlower = savedFlowerPos == null ? input.read(TerrainBlockReferences.REMOTE_FLOWER, GlobalPos.CODEC).orElse(null) : null;
	}

	@Inject(method = "saveAdditional", at = @At("RETURN"))
	private void vanadium$writeFlower(ValueOutput output, CallbackInfo ci) {
		if (savedFlowerPos == null) output.storeNullable(TerrainBlockReferences.REMOTE_FLOWER, GlobalPos.CODEC, vanadium$remoteFlower);
	}
}
