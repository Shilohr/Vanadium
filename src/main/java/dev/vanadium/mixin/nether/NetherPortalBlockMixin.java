package dev.vanadium.mixin.nether;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import dev.vanadium.space.NetherPortals;
import dev.vanadium.space.SolarWorld;
import dev.vanadium.terrain.TerrainBlockAccess;
import dev.vanadium.terrain.TerrainStorage;
import dev.vanadium.terrain.TerrainTravel;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ai.village.poi.PoiTypes;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.NetherPortalBlock;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.level.portal.PortalForcer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import java.util.Optional;

/**
 * Vanilla scales the storage position by 8 between the overworld and the Nether. Each cube stores its faces side by
 * side at its own spacing, so a scaled storage position lands on the wrong face. Between two cubes, a portal leads to
 * the same face at half or twice the distance from the face center.
 */
@Mixin(NetherPortalBlock.class)
public abstract class NetherPortalBlockMixin {
	@WrapOperation(method = "getPortalDestination", at = @At(value = "INVOKE", ordinal = 0,
		target = "Lnet/minecraft/server/level/ServerLevel;dimension()Lnet/minecraft/resources/ResourceKey;"))
	private ResourceKey<Level> vanadium$terrainDimension(ServerLevel source, Operation<ResourceKey<Level>> original) {
		return original.call(TerrainStorage.terrainLevel(source));
	}

	@WrapOperation(
		method = "getPortalDestination",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/block/NetherPortalBlock;getExitPortal(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/BlockPos;ZLnet/minecraft/world/level/border/WorldBorder;)Lnet/minecraft/world/level/portal/TeleportTransition;")
	)
	private TeleportTransition vanadium$survivingExit(NetherPortalBlock portal, ServerLevel target, Entity entity,
			BlockPos entrance, BlockPos scaled, boolean toNether, WorldBorder border, Operation<TeleportTransition> original,
			@Local(argsOnly = true) ServerLevel source) {
		var exit = NetherPortals.exit(source, target, entrance, entity.position(), scaled);
		if (exit == null) return null;
		var level = source.getServer().getLevel(exit.dimension());
		if (level == null || SolarWorld.retired(TerrainStorage.terrainLevel(level))) return null;
		var bounds = level.getWorldBorder();
		var bindings = TerrainBlockAccess.bindings(level);
		if (bindings != null && bindings.pageFrameAt(level.dimension(), exit.pos()) != null && !bounds.isWithinBounds(exit.pos())) return null;
		var result = original.call(portal, level, entity, entrance, bounds.clampToBounds(exit.pos()), toNether, bounds);
		return TerrainTravel.arrival(entity, result);
	}

	/** A second physical radius search would load unrelated storage slots, and could pick an unrelated portal. */
	@WrapOperation(method = "getExitPortal", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/level/portal/PortalForcer;findClosestPortalPosition(Lnet/minecraft/core/BlockPos;ZLnet/minecraft/world/level/border/WorldBorder;)Ljava/util/Optional;"))
	private Optional<BlockPos> vanadium$chosenPartner(PortalForcer forcer, BlockPos goal, boolean nether, WorldBorder border,
			Operation<Optional<BlockPos>> original, @Local(argsOnly = true) ServerLevel target) {
		var bindings = TerrainBlockAccess.bindings(target);
		if (bindings == null || bindings.pageFrameAt(target.dimension(), goal) == null) return original.call(forcer, goal, nether, border);
		return target.getPoiManager().existsAtPosition(PoiTypes.NETHER_PORTAL.unwrapKey().orElseThrow(), goal) && target.getBlockState(goal).is(Blocks.NETHER_PORTAL)
			? Optional.of(goal) : Optional.empty();
	}
}
