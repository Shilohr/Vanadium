package dev.vanadium.mixin.space;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import dev.vanadium.space.InheritedGateway;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.EndGatewayBlock;
import net.minecraft.world.level.block.entity.TheEndGatewayBlockEntity;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

@Mixin(EndGatewayBlock.class)
public abstract class GatewayTravelMixin {
	@WrapOperation(method = "getPortalDestination", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/level/block/entity/TheEndGatewayBlockEntity;getPortalPosition(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/phys/Vec3;"))
	private Vec3 vanadium$landing(TheEndGatewayBlockEntity gateway, ServerLevel level, BlockPos pos, Operation<Vec3> original,
			@Share("exitLevel") LocalRef<ServerLevel> exitLevel) {
		var remote = ((InheritedGateway) gateway).vanadium$remoteLanding(level);
		if (remote == null) return original.call(gateway, level, pos);
		exitLevel.set(level.getServer().getLevel(remote.dimension()));
		return Vec3.atBottomCenterOf(remote.pos());
	}

	@ModifyArg(method = "getPortalDestination", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/level/portal/TeleportTransition;<init>(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/Vec3;FFLjava/util/Set;Lnet/minecraft/world/level/portal/TeleportTransition$PostTeleportTransition;)V"), index = 0)
	private ServerLevel vanadium$exitLevel(ServerLevel level, @Share("exitLevel") LocalRef<ServerLevel> exitLevel) {
		return exitLevel.get() == null ? level : exitLevel.get();
	}
}
