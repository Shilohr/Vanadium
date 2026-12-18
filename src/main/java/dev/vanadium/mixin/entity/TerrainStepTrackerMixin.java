package dev.vanadium.mixin.entity;

import dev.vanadium.terrain.TerrainMovement;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.PositionStep;
import net.minecraft.world.entity.SteppedInterpolationTracker;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

import java.util.List;

@Mixin(SteppedInterpolationTracker.class)
public abstract class TerrainStepTrackerMixin implements TerrainMovement.Interpolation {
	@Shadow @Final private List<PositionStep> trackedSteps;
	@Shadow private Vec3 predictedDelta;

	@Override public void vanadium$turnInterpolation(Entity entity, TerrainMovement motion) {
		trackedSteps.replaceAll(step -> motion.step(entity, step));
		predictedDelta = motion.from().vectorTo(motion.to(), predictedDelta);
	}
}
