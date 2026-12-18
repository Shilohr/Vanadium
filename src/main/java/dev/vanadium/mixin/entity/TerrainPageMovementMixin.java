package dev.vanadium.mixin.entity;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.vanadium.gravity.FireworkAttachmentAccess;
import dev.vanadium.terrain.TerrainMovement;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

import java.util.ArrayDeque;
import java.util.List;

@Mixin(Entity.class)
public abstract class TerrainPageMovementMixin implements TerrainMovement.History {
	@Shadow private @Nullable Vec3 lastKnownPosition;
	@Shadow private Vec3 lastKnownSpeed;
	@Shadow @Final private ArrayDeque<Entity.Movement> movementThisTick;
	@Shadow @Final private List<Entity.Movement> finalMovementsThisTick;

	@WrapMethod(method = "move")
	private void vanadium$moveInPage(MoverType type, Vec3 delta, Operation<Void> original) {
		var self = (Entity) (Object) this;
		var source = TerrainMovement.source(self);
		boolean steered = self.getControllingPassenger() instanceof Player;
		boolean simulate = source != null && !(self instanceof Player) && !self.isPassenger()
			&& !(self instanceof FireworkAttachmentAccess rocket && rocket.vanadium$boostedEntity() != null)
			&& (self.level().isClientSide() ? steered && self.isLocalInstanceAuthoritative() : !steered);
		original.call(type, delta);
		if (simulate) TerrainMovement.afterMove(self, source);
	}

	@Override public void vanadium$turnMovement(TerrainMovement motion) {
		var self = (Entity) (Object) this;
		if (lastKnownPosition != null) lastKnownPosition = motion.feet(self, lastKnownPosition);
		lastKnownSpeed = motion.from().vectorTo(motion.to(), lastKnownSpeed);
		self.mainSupportingBlockPos = self.mainSupportingBlockPos.map(p -> motion.to().storage(motion.from().local(p)));
		for (int i = movementThisTick.size(); i > 0; --i)
			movementThisTick.addLast(vanadium$segment(self, movementThisTick.removeFirst(), motion));
		finalMovementsThisTick.replaceAll(step -> vanadium$segment(self, step, motion));
	}

	@Unique private static Entity.Movement vanadium$segment(Entity entity, Entity.Movement step, TerrainMovement motion) {
		var start = motion.feet(entity, step.from());
		var end = motion.feet(entity, step.to());
		var requested = step.axisDependentOriginalMovement();
		return requested.isEmpty() ? new Entity.Movement(start, end)
			: new Entity.Movement(start, end, motion.from().vectorTo(motion.to(), requested.get()));
	}
}
