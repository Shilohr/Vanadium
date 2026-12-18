package dev.vanadium.client.mixin.player;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.vanadium.client.CubeFlight;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** The block pick of the local player starts at the eye that the camera shows. See {@link CubeFlight#pickEye}. */
@Mixin(Entity.class)
public abstract class EntityPickMixin {
	@WrapOperation(method = "pick", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;getEyePosition(F)Lnet/minecraft/world/phys/Vec3;"))
	private Vec3 vanadium$pickFromShownEye(Entity entity, float partialTicks, Operation<Vec3> original) {
		return CubeFlight.pickEye(entity, partialTicks, original.call(entity, partialTicks));
	}

	@WrapOperation(method = "pick", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;getViewVector(F)Lnet/minecraft/world/phys/Vec3;"))
	private Vec3 vanadium$pickAlongShownLook(Entity entity, float partialTicks, Operation<Vec3> original) {
		return CubeFlight.viewLook(entity, partialTicks, original.call(entity, partialTicks));
	}
}
