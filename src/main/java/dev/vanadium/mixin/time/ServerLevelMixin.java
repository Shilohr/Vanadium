package dev.vanadium.mixin.time;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import dev.vanadium.time.CubeTime;
import dev.vanadium.seam.SeamInteraction;
import dev.vanadium.cube.SeamLayout;
import dev.vanadium.space.TerrainTickOrder;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerLevel.class)
public abstract class ServerLevelMixin implements TerrainTickOrder.LevelClock {
	@org.spongepowered.asm.mixin.Shadow protected abstract void tickTime();
	@org.spongepowered.asm.mixin.Unique private @org.jspecify.annotations.Nullable TerrainTickOrder vanadium$order;
	@Override public TerrainTickOrder vanadium$tickOrder() { return vanadium$order; }

	@Inject(method = "tick", at = @At("HEAD"), cancellable = true)
	private void vanadium$freezeRetiredTerrain(CallbackInfo ci) {
		var level = (ServerLevel) (Object) this;
		if (dev.vanadium.space.SolarWorld.retired(level)) {
			// The overworld container still owns shared game time and scheduled functions after its body retires.
			if (level.getServer().tickRateManager().runsNormally()) tickTime();
			ci.cancel();
		}
	}
	@WrapOperation(method = "tick", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/players/SleepStatus;areEnoughDeepSleeping(ILjava/util/List;)Z"))
	private boolean vanadium$restWithoutSkipping(net.minecraft.server.players.SleepStatus status, int percentage,
			java.util.List<ServerPlayer> players, Operation<Boolean> original) {
		return dev.vanadium.terrain.TerrainPoint.layout((ServerLevel) (Object) this) == null && original.call(status, percentage, players);
	}

	/** The generator of a cube level has its layout from the chunk map, which the level makes in its constructor. */
	@Inject(method = "<init>", at = @At("TAIL"))
	private void vanadium$registerCube(CallbackInfo ci) {
		var level = (ServerLevel) (Object) this;
		vanadium$order = TerrainTickOrder.forLevel(level);
		dev.vanadium.space.CelestialWorld.initialize(level);
		SeamLayout.registerServerLevel(level);
	}

	/** An entity reads the darkness of its own face in its goals, such as a zombie that burns or a spider that turns calm. */
	@WrapMethod(method = "tickNonPassenger")
	private void vanadium$tickAtLocalTime(Entity entity, Operation<Void> original) {
		CubeTime.at((ServerLevel) (Object) this, entity.getX(), entity.getY(), entity.getZ(), () -> original.call(entity));
	}

	@WrapMethod(method = "tickChunk")
	private void vanadium$tickChunkAtLocalTime(LevelChunk chunk, int tickSpeed, Operation<Void> original) {
		CubeTime.at((ServerLevel) (Object) this, chunk.getPos().getMiddleBlockX(), chunk.getMaxY(), chunk.getPos().getMiddleBlockZ(), () -> original.call(chunk, tickSpeed));
	}

	// Players see the crack of a block across a seam, so the distance check uses the player moved into the region of the block.
	@WrapOperation(method = "destroyBlockProgress", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerPlayer;getX()D"))
	private double vanadium$crackViewerX(ServerPlayer player, Operation<Double> original, @Local(argsOnly = true) BlockPos pos) {
		return this.vanadium$viewer(player, pos).x;
	}

	@WrapOperation(method = "destroyBlockProgress", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerPlayer;getY()D"))
	private double vanadium$crackViewerY(ServerPlayer player, Operation<Double> original, @Local(argsOnly = true) BlockPos pos) {
		return this.vanadium$viewer(player, pos).y;
	}

	@WrapOperation(method = "destroyBlockProgress", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerPlayer;getZ()D"))
	private double vanadium$crackViewerZ(ServerPlayer player, Operation<Double> original, @Local(argsOnly = true) BlockPos pos) {
		return this.vanadium$viewer(player, pos).z;
	}

	// Particles and explosions reach players across a seam in the same way.
	@WrapOperation(
		method = "sendParticles(Lnet/minecraft/server/level/ServerPlayer;ZDDDLnet/minecraft/network/protocol/Packet;)Z",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerPlayer;blockPosition()Lnet/minecraft/core/BlockPos;")
	)
	private BlockPos vanadium$particleViewer(
		ServerPlayer player, Operation<BlockPos> original, @Local(argsOnly = true, ordinal = 0) double x, @Local(argsOnly = true, ordinal = 2) double z
	) {
		return BlockPos.containing(this.vanadium$viewer(player, x, z));
	}

	@WrapOperation(method = "explode", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerPlayer;distanceToSqr(Lnet/minecraft/world/phys/Vec3;)D"))
	private double vanadium$explosionViewer(ServerPlayer player, Vec3 center, Operation<Double> original) {
		return this.vanadium$viewer(player, center.x, center.z).distanceToSqr(center);
	}

	private Vec3 vanadium$viewer(ServerPlayer player, BlockPos pos) {
		return this.vanadium$viewer(player, pos.getX() + 0.5, pos.getZ() + 0.5);
	}

	private Vec3 vanadium$viewer(ServerPlayer player, double x, double z) {
		SeamLayout layout = SeamLayout.of((ServerLevel) (Object) this);
		return layout == null ? player.position() : SeamInteraction.intoRegionOf(layout, player.position(), x, z);
	}
}
