package dev.vanadium.mixin.space;

import dev.vanadium.space.InheritedGateway;
import dev.vanadium.space.SolarWorld;
import dev.vanadium.space.TerrainBlockReferences;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.TheEndGatewayBlockEntity;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(TheEndGatewayBlockEntity.class)
public abstract class GatewayTargetMixin implements InheritedGateway {
	@Shadow private BlockPos exitPortal;
	@Shadow private boolean exactTeleport;
	@Shadow private static BlockPos findExitPosition(Level level, BlockPos exit) { throw new AssertionError(); }
	@Unique private GlobalPos vanadium$remoteExit;

	@Inject(method = "loadAdditional", at = @At("RETURN"))
	private void vanadium$readExit(ValueInput input, CallbackInfo ci) {
		vanadium$remoteExit = exitPortal == null ? input.read(TerrainBlockReferences.REMOTE_EXIT, GlobalPos.CODEC).orElse(null) : null;
	}

	@Inject(method = "saveAdditional", at = @At("RETURN"))
	private void vanadium$writeExit(ValueOutput output, CallbackInfo ci) {
		output.storeNullable(TerrainBlockReferences.REMOTE_EXIT, GlobalPos.CODEC, vanadium$remoteExit);
	}

	@Inject(method = "setExitPosition", at = @At("HEAD"))
	private void vanadium$replaceExit(BlockPos pos, boolean exact, CallbackInfo ci) {
		vanadium$remoteExit = null;
	}

	@Override public GlobalPos vanadium$remoteLanding(ServerLevel level) {
		if (vanadium$remoteExit == null) return null;
		var solar = SolarWorld.of(level.getServer());
		if (solar == null) return null;
		var link = solar.terrain().resolve(vanadium$remoteExit);
		var target = level.getServer().getLevel(link.dimension());
		if (target == null || SolarWorld.retired(target) || !Level.isInSpawnableBounds(link.pos())) return null;
		return exactTeleport ? link : GlobalPos.of(target.dimension(), findExitPosition(target, link.pos()));
	}
}
