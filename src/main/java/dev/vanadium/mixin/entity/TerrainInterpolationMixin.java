package dev.vanadium.mixin.entity;

import dev.vanadium.terrain.TerrainMovement;
import net.minecraft.core.PositionAndRotation;
import net.minecraft.world.entity.AbstractInterpolationHandler;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

@Mixin(AbstractInterpolationHandler.class)
public abstract class TerrainInterpolationMixin implements TerrainMovement.Interpolation {
	@Shadow @Final protected PositionAndRotation.Mutable lastPositionAndRotation;
	@Shadow protected abstract PositionAndRotation.Mutable interpolationData();

	@Override public void vanadium$turnInterpolation(Entity entity, TerrainMovement motion) {
		if (!((AbstractInterpolationHandler) (Object) this).hasActiveInterpolation()) return;
		motion.turnPose(entity, lastPositionAndRotation);
		var target = interpolationData();
		motion.turnPose(entity, target);
		if (target instanceof TerrainMovement.Interpolation path) path.vanadium$turnInterpolation(entity, motion);
	}
}
