package dev.vanadium.mixin.entity;

import dev.vanadium.cube.SeamLayout;
import dev.vanadium.seam.SeamCrossing;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.vehicle.minecart.AbstractMinecart;
import net.minecraft.world.entity.vehicle.minecart.MinecartBehavior;
import net.minecraft.world.entity.vehicle.minecart.OldMinecartBehavior;
import net.minecraft.world.level.block.BaseRailBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyConstant;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Both parts of vanilla rail acceleration use the local ground-normal strength. */
@Mixin(OldMinecartBehavior.class)
public abstract class OldMinecartBehaviorMixin extends MinecartBehavior {
	@Unique private static final double SLIDE_SPEED = 0.0078125;

	protected OldMinecartBehaviorMixin(AbstractMinecart minecart) {
		super(minecart);
	}

	@ModifyConstant(method = "moveAlongTrack", require = 1, constant = @Constant(doubleValue = SLIDE_SPEED))
	private double vanadium$noStraightSlide(double slideSpeed) {
		return this.vanadium$railGravity() != null ? 0.0 : slideSpeed;
	}

	/**
	 * Vanilla's height-change term accelerates downhill travel and brakes uphill travel in addition to its initial
	 * slide impulse. Ground-normal gravity agrees with that slope: scale the term instead of deleting it everywhere.
	 */
	@ModifyConstant(method = "moveAlongTrack", require = 1, constant = @Constant(doubleValue = 0.05))
	private double vanadium$scaledHeightChange(double rate) {
		Vec3 pull = this.vanadium$railGravity();
		return pull == null ? rate : rate * -pull.y;
	}

	@Unique
	private @Nullable Vec3 vanadium$railGravity() {
		SeamLayout layout = SeamLayout.of(this.minecart.level());
		if (layout == null) {
			return null;
		}
		Vec3 center = this.minecart.getBoundingBox().getCenter();
		return layout.gravity.accelerationAt(center.x, center.y, center.z);
	}

	/** Before vanilla reads the speed: it keeps the speed in a local and sets it back after the slope. */
	@Inject(method = "moveAlongTrack", at = @At("HEAD"))
	private void vanadium$turnedSlide(ServerLevel level, CallbackInfo ci) {
		BlockState state = level.getBlockState(this.minecart.getCurrentBlockPosOrRailBelow());
		if (!(state.getBlock() instanceof BaseRailBlock rail)) {
			return;
		}
		Vec3 pull = SeamCrossing.slopePull(this.minecart, state.getValue(rail.getShapeProperty()), this.minecart.isInWater() ? SLIDE_SPEED * 0.2 : SLIDE_SPEED);
		if (pull != null) {
			this.setDeltaMovement(this.getDeltaMovement().add(pull));
		}
	}
}
