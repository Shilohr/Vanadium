package dev.vanadium.mixin.entity;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import dev.vanadium.gravity.GravityMotion;
import dev.vanadium.terrain.TerrainBlockAccess;
import dev.vanadium.terrain.TerrainTravel;
import dev.vanadium.seam.SeamContact;
import dev.vanadium.seam.SeamInteraction;
import dev.vanadium.cube.SeamLayout;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.AbstractBedBlock;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LivingEntity.class)
public abstract class LivingEntityMixin extends Entity {
	public LivingEntityMixin(EntityType<?> type, Level level) {
		super(type, level);
	}

	@WrapMethod(method = "startSleeping")
	private boolean vanadium$sleepAtOwner(BlockPos head, Operation<Boolean> original) {
		var access = TerrainBlockAccess.redirect(level(), head);
		if (access == null) return original.call(head);
		if (access.owner() == null) return false;
		var look = access.source().coordinates().lookTo(access.owner().coordinates(), getYRot(), getXRot());
		if (access.level() == level()) {
			if (!original.call(access.pos())) return false;
			setYRot(look.y);
			setXRot(look.x);
			return true;
		}
		var state = access.level().getBlockState(access.pos());
		if (!(state.getBlock() instanceof AbstractBedBlock bed) || bed.getSleepHeight(state, access.level(), access.pos()).isEmpty()) return false;
		var arrived = teleport(new TeleportTransition(access.level(), Vec3.atBottomCenterOf(access.pos()), Vec3.ZERO,
			look.y, look.x, TeleportTransition.DO_NOTHING));
		return arrived instanceof LivingEntity sleeper && sleeper.startSleeping(access.pos());
	}

	@Inject(method = "stopSleeping", at = @At("RETURN"))
	private void vanadium$wakeOnOwner(CallbackInfo ci) {
		if (!(level() instanceof net.minecraft.server.level.ServerLevel server)) return;
		var page = TerrainBlockAccess.redirect(server, blockPosition());
		if (page == null || page.owner() == null) return;
		var stand = new TeleportTransition(server, position(), getDeltaMovement(), getYRot(), getXRot(), TeleportTransition.DO_NOTHING);
		var arrival = TerrainTravel.arrival(this, stand);
		if (arrival != null) teleport(arrival);
	}

	// The friction of the ground past the wedge is the friction of the block across the seam (see SeamContact).
	@WrapOperation(method = "travelInAir", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/Level;getBlockState(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;"))
	private BlockState vanadium$frictionAcrossSeam(Level level, BlockPos pos, Operation<BlockState> original) {
		return SeamContact.acting(level, pos, original.call(level, pos));
	}

	/** A mob sees a target across a seam along the ray that the seam rendering shows, through the blocks of both faces. */
	@Inject(
		method = "hasLineOfSight(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/level/ClipContext$Block;Lnet/minecraft/world/level/ClipContext$Fluid;D)Z",
		at = @At("HEAD"),
		cancellable = true
	)
	private void vanadium$lineOfSightAcrossSeams(Entity target, ClipContext.Block block, ClipContext.Fluid fluid, double eyeY, CallbackInfoReturnable<Boolean> cir) {
		SeamLayout layout = target.level() == this.level() ? SeamLayout.of(this.level()) : null;
		int[] m = layout == null ? null : SeamInteraction.regionMotion(layout, target.getX(), target.getZ(), this.getX(), this.getZ());
		if (m == null) {
			return;
		}
		Vec3 from = new Vec3(this.getX(), this.getEyeY(), this.getZ());
		Vec3 to = SeamInteraction.move(m, new Vec3(target.getX(), eyeY, target.getZ()));
		cir.setReturnValue(
			to.distanceTo(from) <= 128.0 && SeamInteraction.clip(this.level(), layout, new ClipContext(from, to, block, fluid, this)).getType() == HitResult.Type.MISS
		);
	}

	// The knockback points away from where the attacker shows, also when it is stored in another face region.
	@ModifyExpressionValue(method = "dealDefaultKnockback", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/damagesource/DamageSource;getSourcePosition()Lnet/minecraft/world/phys/Vec3;"))
	private @Nullable Vec3 vanadium$sourceInOwnRegion(@Nullable Vec3 source) {
		SeamLayout layout = source == null ? null : SeamLayout.of(this.level());
		return layout == null ? source : SeamInteraction.intoRegionOf(layout, source, this.getX(), this.getZ());
	}

	// The extra knockback follows the look of the attacker, a direction of its own region.
	@WrapOperation(method = "causeExtraKnockback", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;knockback(DDDLnet/minecraft/world/damagesource/DamageSource;FZ)V"))
	private void vanadium$extraKnockbackAcrossSeam(
		LivingEntity target, double power, double xd, double zd, DamageSource source, float damage, boolean comesFromEffect, Operation<Void> original
	) {
		SeamLayout layout = SeamLayout.of(this.level());
		Vec3 direction = layout == null ? new Vec3(xd, 0.0, zd)
			: SeamInteraction.turnIntoRegionOf(layout, new Vec3(xd, 0.0, zd), this.getX(), this.getZ(), target.getX(), target.getZ());
		original.call(target, power, direction.x, direction.z, source, damage, comesFromEffect);
	}

	/** Drift first, then kick: vanilla's travel order is a symplectic step when vacuum drag is one. */
	@WrapOperation(method = "travelInAir", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;handleRelativeFrictionAndCalculateMovement(Lnet/minecraft/world/phys/Vec3;F)Lnet/minecraft/world/phys/Vec3;"))
	private Vec3 vanadium$physicalMovement(LivingEntity self, Vec3 input, float friction, Operation<Vec3> original, @Share("acceleration") LocalRef<Vec3> shared) {
		Vec3 movement = original.call(self, input, friction);
		Vec3 pull = self.hasEffect(MobEffects.LEVITATION) || self instanceof Player player && player.getAbilities().flying
			? null : GravityMotion.acceleration(this, this.getEffectiveGravity());
		if (pull == null) {
			return movement;
		}
		pull = GravityMotion.supported(this, pull, movement);
		shared.set(pull);
		return movement.add(pull.x, 0.0, pull.z);
	}

	/** Replace the vertical component, rather than adding a second gravity force after vanilla's one. */
	@WrapOperation(method = "travelInAir", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;getEffectiveGravity()D"))
	private double vanadium$physicalVertical(LivingEntity self, Operation<Double> original, @Share("acceleration") LocalRef<Vec3> shared) {
		Vec3 pull = shared.get();
		return pull == null ? original.call(self) : -pull.y;
	}

	@WrapOperation(method = "travelInAir", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;setDeltaMovement(DDD)V", ordinal = 1))
	private void vanadium$physicalAirDrag(LivingEntity self, double x, double y, double z, Operation<Void> original,
		@Share("acceleration") LocalRef<Vec3> shared, @Local(name = "movement") Vec3 movement, @Local double movementY,
		@Local(name = "blockFriction") float blockFriction, @Local(name = "airDrag") float airDrag,
		@Local(name = "verticalFriction") float verticalFriction) {
		Vec3 pull = shared.get();
		if (pull == null || this.onGround()) {
			original.call(self, x, y, z);
		} else {
			// On the takeoff tick blockFriction still belongs to the supporting face. Folding it into gravity-frame
			// drag transferred normal jump lift into horizontal speed, driving sprint jumps into the obstacle.
			Vec3 contact = new Vec3(movement.x * blockFriction, movementY, movement.z * blockFriction);
			double density = GravityMotion.airDensity(this);
			Vec3 dragged = GravityMotion.drag(contact, GravityMotion.pull(this), Math.pow(airDrag, density), Math.pow(verticalFriction, density));
			original.call(self, dragged.x, dragged.y, dragged.z);
		}
	}

	/** Falling is motion along gravity, including after a crossing where storage Y can have changed sign. */
	@Inject(method = "getEffectiveGravity", at = @At("HEAD"), cancellable = true)
	private void vanadium$fallingAlongGravity(CallbackInfoReturnable<Double> cir) {
		Vec3 pull = GravityMotion.pull(this);
		if (pull != null) {
			LivingEntity self = (LivingEntity) (Object) this;
			double gravity = this.getGravity();
			if (this.getDeltaMovement().dot(pull) >= 0.0 && self.hasEffect(MobEffects.SLOW_FALLING)) {
				gravity = Math.min(gravity, 0.01);
			}
			cir.setReturnValue(gravity);
		}
	}

	@ModifyExpressionValue(method = "updateFallFlyingMovement", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;getEffectiveGravity()D"))
	private double vanadium$glideStrength(double gravity) {
		Vec3 acceleration = GravityMotion.acceleration(this, gravity);
		return acceleration == null ? gravity : acceleration.length();
	}

	/** Wings require air for lift, steering and drag. In vacuum they follow the same kick-drift orbit as a projectile. */
	@WrapMethod(method = "updateFallFlyingMovement")
	private Vec3 vanadium$glideAtmosphere(Vec3 movement, Operation<Vec3> original) {
		double density = GravityMotion.airDensity(this);
		Vec3 acceleration = density < 1.0 ? GravityMotion.acceleration(this, this.getEffectiveGravity()) : null;
		if (acceleration == null) {
			return original.call(movement);
		}
		Vec3 ballistic = movement.add(acceleration);
		return density == 0.0 ? ballistic : ballistic.lerp(original.call(movement), density);
	}

	/** Snapping small storage-axis components to zero bends a ballistic path near its apex. */
	@WrapOperation(method = "aiStep", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;setDeltaMovement(DDD)V", ordinal = 0))
	private void vanadium$keepAirMomentum(LivingEntity self, double x, double y, double z, Operation<Void> original,
		@Local(name = "movement") Vec3 movement) {
		if (!this.onGround() && !self.isInLiquid() && !self.onClimbable() && SeamLayout.of(this.level()) != null) {
			original.call(self, movement.x, movement.y, movement.z);
		} else {
			original.call(self, x, y, z);
		}
	}

	@WrapOperation(method = "jumpFromGround", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;setDeltaMovement(DDD)V"))
	private void vanadium$jumpAlongUp(LivingEntity self, double x, double y, double z, Operation<Void> original, @Local float jumpPower) {
		Vec3 pull = GravityMotion.pull(this);
		// A grounded jump pushes away from the supporting collision face, preserving tangential momentum.
		// Tilting this impulse with gravity launched the body into uphill blocks before its feet cleared them.
		if (pull == null || this.onGround()) {
			original.call(self, x, y, z);
		} else {
			Vec3 jumped = GravityMotion.jump(this.getDeltaMovement(), jumpPower, pull);
			original.call(self, jumped.x, jumped.y, jumped.z);
		}
	}

	/** Grounded sprint follows the supporting surface; a gravity-tangent boost was pushing uphill jumps into it. */
	@WrapOperation(method = "jumpFromGround", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;addDeltaMovement(Lnet/minecraft/world/phys/Vec3;)V"))
	private void vanadium$sprintJump(LivingEntity self, Vec3 impulse, Operation<Void> original) {
		Vec3 down = GravityMotion.pull(this);
		if (down != null && down.lengthSqr() >= 1.0E-16) {
			Vec3 look = self.getLookAngle();
			Vec3 tangent = look.subtract(down.scale(look.dot(down) / down.lengthSqr()));
			if (tangent.lengthSqr() < 1.0E-4) {
				tangent = impulse.subtract(down.scale(impulse.dot(down) / down.lengthSqr()));
			}
			if (this.onGround()) {
				tangent = tangent.horizontal();
			}
			if (tangent.lengthSqr() >= 1.0E-4) {
				impulse = tangent.normalize().scale(impulse.length());
			}
		}
		original.call(self, impulse);
	}

	/** Fluid drag and its small sinking impulse keep their vanilla strength, directed along the same field. */
	@WrapMethod(method = "getFluidFallingAdjustedMovement")
	private Vec3 vanadium$fluidPull(double gravity, boolean falling, Vec3 movement, Operation<Vec3> original) {
		Vec3 pull = GravityMotion.pull(this);
		Vec3 adjusted = original.call(gravity, pull == null ? falling : movement.dot(pull) >= 0.0, movement);
		return pull == null ? adjusted : movement.subtract(pull.scale(adjusted.y - movement.y));
	}

	@WrapOperation(method = "travelInLava", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;addDeltaMovement(DDD)V"))
	private void vanadium$lavaPull(LivingEntity entity, double x, double y, double z, Operation<Void> original) {
		Vec3 pull = GravityMotion.pull(this);
		if (pull == null) original.call(entity, x, y, z);
		else original.call(entity, x - y * pull.x, -y * pull.y, z - y * pull.z);
	}

	/** Gravity and lift act along physical up, including when velocity is temporarily in the flight frame. */
	@WrapOperation(method = "updateFallFlyingMovement", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/phys/Vec3;add(DDD)Lnet/minecraft/world/phys/Vec3;", ordinal = 0))
	private Vec3 vanadium$glidePull(Vec3 movement, double x, double y, double z, Operation<Vec3> original) {
		Vec3 pull = GravityMotion.acceleration(this, this.getEffectiveGravity());
		return pull == null || pull.lengthSqr() < 1.0E-16 ? original.call(movement, x, y, z)
			: movement.subtract(pull.scale(y / pull.length()));
	}

}
