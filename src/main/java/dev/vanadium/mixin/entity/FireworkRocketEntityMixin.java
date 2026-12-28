package dev.vanadium.mixin.entity;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.vanadium.gravity.FireworkAttachmentAccess;
import dev.vanadium.gravity.GravityMotion;
import dev.vanadium.cube.SeamLayout;
import java.util.OptionalInt;
import java.util.UUID;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.projectile.FireworkRocketEntity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(FireworkRocketEntity.class)
public abstract class FireworkRocketEntityMixin extends Projectile implements FireworkAttachmentAccess {
	@Shadow @Final private static EntityDataAccessor<OptionalInt> DATA_ATTACHED_TO_TARGET;
	@Shadow private @Nullable LivingEntity attachedToEntity;
	@Unique private @Nullable UUID vanadium$pendingRider;

	protected FireworkRocketEntityMixin(EntityType<? extends Projectile> type, Level level) {
		super(type, level);
	}

	@Override
	public @Nullable UUID vanadium$boostedEntity() {
		return this.attachedToEntity == null ? this.vanadium$pendingRider : this.attachedToEntity.getUUID();
	}

	@Override
	public boolean isAlwaysTicking() {
		// Like its rider, a live boost must survive outrunning the terrain's ticking sections.
		return this.entityData.get(DATA_ATTACHED_TO_TARGET).isPresent() && (SeamLayout.of(this.level()) != null
			|| dev.vanadium.terrain.TerrainMovement.source(this) != null)
			|| super.isAlwaysTicking();
	}

	@Override
	public void restoreFrom(Entity original) {
		super.restoreFrom(original);
		// Vanilla copies remaining lifetime and the item, but omits the attachment. A lunar
		// handoff must keep the same live rocket, even if its rider transfers later in the tick.
		if (original instanceof FireworkAttachmentAccess source) this.vanadium$pendingRider = source.vanadium$boostedEntity();
		this.vanadium$resolveRider();
	}

	@Inject(method = "tick", at = @At("HEAD"))
	private void vanadium$finishAttachment(CallbackInfo ci) {
		this.vanadium$resolveRider();
	}

	@Unique
	private void vanadium$resolveRider() {
		if (this.vanadium$pendingRider != null && this.level() instanceof ServerLevel server
			&& server.getEntity(this.vanadium$pendingRider) instanceof LivingEntity rider) {
			this.attachedToEntity = rider;
			this.entityData.set(DATA_ATTACHED_TO_TARGET, OptionalInt.of(rider.getId()));
			this.vanadium$pendingRider = null;
		}
	}

	@Override
	protected boolean canHitEntity(Entity entity) {
		// At orbital speeds the rider can move beyond the projectile's old bounds before
		// this tick brings it back to the hand. Vanilla then considers it to have left its
		// owner and explodes against that same rider immediately after following the hand.
		return entity != this.attachedToEntity && super.canHitEntity(entity);
	}

	@WrapOperation(method = "tick", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/entity/LivingEntity;addDeltaMovement(DDD)V"))
	private void vanadium$atmosphericBoost(LivingEntity rider, double x, double y, double z, Operation<Void> original) {
		double density = GravityMotion.airDensity(rider);
		if (density >= 1) {
			original.call(rider, x, y, z);
		} else {
			Vec3 delta = GravityMotion.rocketImpulse(rider.getDeltaMovement(), rider.getLookAngle(), density);
			original.call(rider, delta.x, delta.y, delta.z);
		}
	}

	@WrapOperation(method = "tick", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/level/Level;playSound(Lnet/minecraft/world/entity/Entity;DDDLnet/minecraft/sounds/SoundEvent;Lnet/minecraft/sounds/SoundSource;FF)V"))
	private void vanadium$carriedLaunchSound(Level level, @Nullable Entity except, double x, double y, double z,
			SoundEvent sound, SoundSource source, float volume, float pitch, Operation<Void> original) {
		// An orbital rider can outrun a position-only sound before its packet arrives.
		if (this.attachedToEntity != null && this.isAlwaysTicking()) {
			level.playSound(except, this.attachedToEntity, sound, source, volume, pitch);
		} else {
			original.call(level, except, x, y, z, sound, source, volume, pitch);
		}
	}
}
