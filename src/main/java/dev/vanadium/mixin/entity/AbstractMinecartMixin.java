package dev.vanadium.mixin.entity;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.vanadium.gravity.GravityMotion;
import dev.vanadium.seam.SeamCrossing;
import net.minecraft.world.entity.vehicle.minecart.AbstractMinecart;
import net.minecraft.world.entity.vehicle.minecart.MinecartBehavior;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/** A cart on its way across an edge moves along the gap there in place of the minecart physics (SeamCrossing.guideAcross). */
@Mixin(AbstractMinecart.class)
public abstract class AbstractMinecartMixin {
	/** Less than this part of a tick left on arrival is not worth a run of the physics, which scales the speed by its inverse. */
	@Unique private static final double MIN_REST = 0.25;

	/** Track speed limits must not clip a free body's sideways orbital velocity in vacuum. */
	@ModifyExpressionValue(method = "comeOffTrack", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/vehicle/minecart/AbstractMinecart;getMaxSpeed(Lnet/minecraft/server/level/ServerLevel;)D"))
	private double vanadium$vacuumSpeed(double speed) {
		AbstractMinecart self = (AbstractMinecart) (Object) this;
		return !self.onGround() && GravityMotion.airDensity(self) == 0.0 ? Double.MAX_VALUE : speed;
	}

	@WrapOperation(method = "tick", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/vehicle/minecart/MinecartBehavior;tick()V"))
	private void vanadium$guideAcross(MinecartBehavior behavior, Operation<Void> original) {
		AbstractMinecart self = (AbstractMinecart) (Object) this;
		double rest = self.level().isClientSide() ? -1.0 : SeamCrossing.guideAcross(self);
		if (rest < 0.0) {
			original.call(behavior);
		} else if (rest >= MIN_REST) {
			// The rest of the tick goes along the rail at the part of the speed that is left, which then comes back.
			self.setDeltaMovement(self.getDeltaMovement().scale(rest));
			original.call(behavior);
			self.setDeltaMovement(self.getDeltaMovement().scale(1.0 / rest));
		}
	}
}
