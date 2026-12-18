package dev.vanadium.mixin.entity;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.sugar.Local;
import dev.vanadium.gravity.GravityMotion;
import dev.vanadium.cube.SeamLayout;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.vehicle.boat.AbstractBoat;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Boats add their own pull in {@code floatBoat}, not in {@code applyGravity}. On land and in the air they use the
 * shared field; floating water contact still uses the storage face's fluid surface.
 */
@Mixin(AbstractBoat.class)
public abstract class AbstractBoatMixin {
	@Shadow private AbstractBoat.Status status;

	@WrapMethod(method = "floatBoat")
	private void vanadium$edgeGravity(Operation<Void> original) {
		AbstractBoat self = (AbstractBoat) (Object) this;
		// Coriolis depends on velocity: sample before vanilla adds the gravity that we replace below.
		Vec3 pull = GravityMotion.acceleration(self, self.getGravity());
		original.call();
		if (pull != null && (this.status == AbstractBoat.Status.IN_AIR || this.status == AbstractBoat.Status.ON_LAND)) {
			pull = GravityMotion.supported(self, pull, self.getDeltaMovement());
			double gravity = self.getGravity();
			self.setDeltaMovement(self.getDeltaMovement().add(pull.x, pull.y + gravity, pull.z));
		}
	}

	@WrapOperation(method = "floatBoat", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/vehicle/boat/AbstractBoat;setDeltaMovement(DDD)V", ordinal = 0))
	private void vanadium$airDrag(AbstractBoat self, double x, double y, double z, Operation<Void> original,
		@Local(name = "movement") Vec3 movement) {
		if (this.status == AbstractBoat.Status.IN_AIR) {
			double drag = GravityMotion.airDrag(self, 0.9F);
			x = movement.x * drag;
			z = movement.z * drag;
		}
		original.call(self, x, y, z);
	}

	/**
	 * Over a rounded edge the sea stands in steps. Vanilla counts a boat as under water when water anywhere over its
	 * wide box reaches above its top, and the water of the next higher step did, so the boat sank at each step. On the
	 * curve only the water over the middle of the boat counts; the higher step then lifts the boat as a water level.
	 */
	@Inject(method = "isUnderwater", at = @At("HEAD"), cancellable = true)
	private void vanadium$underwaterOnCurve(CallbackInfoReturnable<AbstractBoat.Status> cir) {
		AbstractBoat self = (AbstractBoat) (Object) this;
		SeamLayout layout = SeamLayout.of(self.level());
		if (layout == null || !layout.inRoundedEdgeBand(Mth.floor(self.getX()), Mth.floor(self.getZ()))) {
			return;
		}
		AABB box = self.getBoundingBox();
		BlockPos pos = BlockPos.containing(self.getX(), box.maxY, self.getZ());
		FluidState fluid = self.level().getFluidState(pos);
		if (fluid.is(FluidTags.WATER) && box.maxY + 0.001 < pos.getY() + fluid.getHeight(self.level(), pos)) {
			cir.setReturnValue(fluid.isSource() ? AbstractBoat.Status.UNDER_WATER : AbstractBoat.Status.UNDER_FLOWING_WATER);
		} else {
			cir.setReturnValue(null);
		}
	}
}
