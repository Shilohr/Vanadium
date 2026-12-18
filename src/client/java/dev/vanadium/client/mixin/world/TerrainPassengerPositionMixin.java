package dev.vanadium.client.mixin.world;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.vanadium.terrain.TerrainMovement;
import dev.vanadium.terrain.TerrainView;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

import java.util.function.Supplier;

/** Vanilla places each rider from two attachment points. Each belongs to its entity's native pose. */
@Mixin(Entity.class)
public abstract class TerrainPassengerPositionMixin {
	@WrapOperation(method = "positionRider(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/entity/Entity$MoveFunction;)V",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;getPassengerRidingPosition(Lnet/minecraft/world/entity/Entity;)Lnet/minecraft/world/phys/Vec3;"))
	private Vec3 vanadium$vehicleSeat(Entity vehicle, Entity rider, Operation<Vec3> seat) {
		var motion = vanadium$rotatedMount(vehicle);
		if (motion == null) return seat.call(vehicle, rider);
		var offset = vanadium$attachment(vehicle, motion, () -> seat.call(vehicle, rider).subtract(vehicle.position()));
		return vehicle.position().add(offset);
	}

	@WrapOperation(method = "positionRider(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/entity/Entity$MoveFunction;)V",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;getVehicleAttachmentPoint(Lnet/minecraft/world/entity/Entity;)Lnet/minecraft/world/phys/Vec3;"))
	private Vec3 vanadium$riderSeat(Entity rider, Entity vehicle, Operation<Vec3> anchor) {
		var motion = vanadium$rotatedMount(vehicle);
		return motion == null ? anchor.call(rider, vehicle) : vanadium$attachment(rider, motion, () -> anchor.call(rider, vehicle));
	}

	@Unique private static @Nullable TerrainMovement vanadium$rotatedMount(Entity vehicle) {
		if (!vehicle.level().isClientSide()) return null;
		var connection = Minecraft.getInstance().getConnection();
		var motion = connection == null ? null : ((TerrainView.Connection) connection).vanadium$terrainView()
			.entityFrame(vehicle.getId(), vehicle.getUUID());
		return motion != null && motion.from().face() != motion.to().face() ? motion : null;
	}

	@Unique private static Vec3 vanadium$attachment(Entity entity, TerrainMovement motion, Supplier<Vec3> nativeOffset) {
		float yaw = entity.getYRot(), pitch = entity.getXRot();
		var nativeLook = new TerrainMovement(motion.to(), motion.from()).look(entity, yaw, pitch);
		double half = entity.getBbHeight() * 0.5;
		try {
			entity.setYRot(nativeLook.y);
			entity.setXRot(nativeLook.x);
			return motion.from().vectorTo(motion.to(), nativeOffset.get().subtract(0, half, 0)).add(0, half, 0);
		} finally {
			entity.setYRot(yaw);
			entity.setXRot(pitch);
		}
	}
}
