package dev.vanadium.mixin.entity;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import dev.vanadium.gravity.GravityMotion;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.projectile.LlamaSpit;
import net.minecraft.world.entity.projectile.ThrowableProjectile;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.entity.vehicle.minecart.AbstractMinecart;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Each target declares getAirDrag; overrides do not inherit Entity's injected return. */
@Mixin({Entity.class, ExperienceOrb.class, AbstractArrow.class, ThrowableProjectile.class, LlamaSpit.class, AbstractMinecart.class})
public abstract class AirDragMixin {
	@ModifyReturnValue(method = "getAirDrag", at = @At("RETURN"))
	private float vanadium$atmosphericDrag(float drag) {
		return GravityMotion.airDrag((Entity) (Object) this, drag);
	}
}
