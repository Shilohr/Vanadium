package dev.vanadium.mixin.entity;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.vanadium.cube.SeamLayout;
import dev.vanadium.gravity.FireworkAttachmentAccess;
import dev.vanadium.seam.SeamInteraction;
import java.util.function.Consumer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.entity.EntityTickList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * An entity near a seam can stand on a block of the next face. When the player joins, its chunk can tick before the
 * chunk across the seam loads, and that block has no collision yet: a chicken fell into the space past the wedge and
 * suffocated in the ground of the next face once it loaded. As vanilla does not tick an entity next to a chunk that
 * is not loaded, the entity waits until it is loaded. Players move on their own and keep ticking.
 */
@Mixin(ServerLevel.class)
public abstract class EntityTickHoldMixin {
	/** ServerLevel also gates its tick list by chunk distance, after the entity manager's always-ticking check. */
	@WrapOperation(method = "tick", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/level/entity/EntityTickList;forEach(Ljava/util/function/Consumer;)V"))
	private void vanadium$tickCarriedBoosts(EntityTickList entities, Consumer<Entity> tick, Operation<Void> original) {
		ServerLevel level = (ServerLevel) (Object) this;
		original.call(entities, (Consumer<Entity>) entity -> {
			if (entity instanceof FireworkAttachmentAccess && entity.isAlwaysTicking() && !entity.isPassenger()) {
				if (!entity.isRemoved() && !level.tickRateManager().isEntityFrozen(entity)) {
					level.guardEntityTick(level::tickNonPassenger, entity);
				}
			} else {
				tick.accept(entity);
			}
		});
	}

	@WrapMethod(method = "tickNonPassenger")
	private void vanadium$holdNearMissingSeam(Entity entity, Operation<Void> original) {
		SeamLayout layout = entity instanceof Player || entity instanceof FireworkAttachmentAccess && entity.isAlwaysTicking()
			? null : SeamLayout.of((ServerLevel) (Object) this);
		if (layout == null || !SeamInteraction.ownerMissing((ServerLevel) (Object) this, layout, entity.getBoundingBox().inflate(1.0))) {
			original.call(entity);
		}
	}
}
