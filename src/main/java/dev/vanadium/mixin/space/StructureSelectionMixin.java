package dev.vanadium.mixin.space;

import dev.vanadium.space.TerrainBlockGeometry;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.StructureBlockEntity;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** A valid 48-cell SAVE selection can have its opposite corner 95 cells from the controller after rotation. */
@Mixin(StructureBlockEntity.class)
public abstract class StructureSelectionMixin {
	@Shadow private BlockPos structurePos;

	@Inject(method = "loadAdditional", at = @At("RETURN"))
	private void vanadium$readRotatedOffset(ValueInput input, CallbackInfo ci) {
		if (!input.getBooleanOr(TerrainBlockGeometry.EXTENDED_OFFSET, false)) return;
		int x = input.getIntOr("posX", structurePos.getX()), y = input.getIntOr("posY", structurePos.getY());
		int z = input.getIntOr("posZ", structurePos.getZ());
		int limit = TerrainBlockGeometry.MAX_ROTATED_OFFSET;
		if (x >= -limit && x <= limit && y >= -limit && y <= limit && z >= -limit && z <= limit)
			structurePos = new BlockPos(x, y, z);
	}

	@Inject(method = "saveAdditional", at = @At("RETURN"))
	private void vanadium$writeRotatedOffset(ValueOutput output, CallbackInfo ci) {
		if (TerrainBlockGeometry.extended(structurePos.getX(), structurePos.getY(), structurePos.getZ()))
			output.putBoolean(TerrainBlockGeometry.EXTENDED_OFFSET, true);
	}
}
