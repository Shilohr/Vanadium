package dev.vanadium.mixin.entity;

import dev.vanadium.terrain.TerrainMovement;
import net.minecraft.core.PositionAndRotation;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

import java.util.List;

@Mixin(targets = "net.minecraft.world.entity.SteppedInterpolationHandler$InterpolationData")
public abstract class TerrainStepQueueMixin implements TerrainMovement.Interpolation {
	@Shadow @Final private PositionAndRotation.Mutable currentStepPosRot;
	@Shadow @Final private List<? extends PositionAndRotation.Mutable> remainingSteps;

	@Override public void vanadium$turnInterpolation(Entity entity, TerrainMovement motion) {
		motion.turnPose(entity, currentStepPosRot);
		for (var step : remainingSteps) motion.turnPose(entity, step);
	}
}
