package dev.vanadium.mixin.block;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import dev.vanadium.seam.SeamInteraction;
import dev.vanadium.cube.SeamLayout;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.ServerExplosion;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

import java.util.List;

/**
 * An explosion next to a seam hurts and pushes the entities that show across it. Positions of those entities move
 * into the region of the explosion, and the push turns back into the region of each entity. Blocks across the seam
 * break through the server reads and writes of {@link LevelMixin}.
 */
@Mixin(ServerExplosion.class)
public abstract class ServerExplosionMixin {
	@Shadow @Final private ServerLevel level;
	@Shadow @Final private Vec3 center;
	@Shadow @Final private @Nullable Entity source;

	@WrapOperation(
		method = "hurtEntities",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerLevel;getEntities(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/AABB;)Ljava/util/List;")
	)
	private List<Entity> vanadium$entitiesAcrossSeams(ServerLevel level, @Nullable Entity except, AABB box, Operation<List<Entity>> original) {
		SeamLayout layout = SeamLayout.of(level);
		return layout == null ? original.call(level, except, box)
			: SeamInteraction.acrossSeams(layout, this.center.x, this.center.z, box, area -> original.call(level, except, area));
	}

	@ModifyExpressionValue(
		method = "hurtEntities",
		at = {
			@At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;position()Lnet/minecraft/world/phys/Vec3;"),
			@At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;getEyePosition()Lnet/minecraft/world/phys/Vec3;")
		}
	)
	private Vec3 vanadium$originInExplosionRegion(Vec3 origin) {
		SeamLayout layout = SeamLayout.of(this.level);
		return layout == null ? origin : SeamInteraction.intoRegionOf(layout, origin, this.center.x, this.center.z);
	}

	@WrapOperation(method = "hurtEntities", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/ServerExplosion;getSeenPercent(Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/entity/Entity;)F"))
	private float vanadium$exposureInEntityRegion(Vec3 center, Entity entity, Operation<Float> original) {
		SeamLayout layout = SeamLayout.of(this.level);
		return original.call(layout == null ? center : SeamInteraction.intoRegionOf(layout, center, entity.getX(), entity.getZ()), entity);
	}

	// The rays from the entity to the center pass the diagonal, where the blocks are read from their owner face.
	@WrapOperation(method = "getSeenPercent", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/Level;clip(Lnet/minecraft/world/level/ClipContext;)Lnet/minecraft/world/phys/BlockHitResult;"))
	private static BlockHitResult vanadium$exposureRayAcrossSeam(Level level, ClipContext context, Operation<BlockHitResult> original) {
		SeamLayout layout = SeamLayout.of(level);
		return layout == null ? original.call(level, context) : SeamInteraction.clip(level, layout, context);
	}

	/** Turn the impulse once, before it goes to the controlling player and the server simulation. */
	@ModifyExpressionValue(method = "hurtEntities", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/phys/Vec3;scale(D)Lnet/minecraft/world/phys/Vec3;"))
	private Vec3 vanadium$pushInEntityRegion(Vec3 direction, @Local(ordinal = 0) Entity entity) {
		SeamLayout layout = SeamLayout.of(this.level);
		return layout == null ? direction : SeamInteraction.turnIntoRegionOf(layout, direction, this.center.x, this.center.z, entity.getX(), entity.getZ());
	}
}
