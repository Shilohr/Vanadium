package dev.vanadium.mixin.block;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import dev.vanadium.terrain.TerrainBlockAccess;
import dev.vanadium.terrain.TerrainFrame;
import dev.vanadium.terrain.TerrainResolver;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.vanadium.cube.SeamLayout;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.level.lighting.BlockLightEngine;
import net.minecraft.world.level.lighting.LightEngine;
import net.minecraft.world.level.lighting.SkyLightEngine;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Light spreads across seams. A face region holds cleared air outside its wedge, so light that stepped there lit
 * nothing on the next face, and sky light that filled that air leaked back into caves next to the seam. A step
 * that leaves the wedge now goes to the block that the position stands for, in the region of the face that owns
 * it, and the cleared air spreads no light. Readers of light outside a wedge already read the owner, see
 * {@code LevelMixin}.
 * <p>
 * The queue entry of a step tells the next node which way it came from, so that it does not step back. Across a
 * seam that direction is in the frame of the other face, so the entry of a turned step lets the node spread in all
 * directions.
 */
@Mixin({BlockLightEngine.class, SkyLightEngine.class})
@SuppressWarnings({"rawtypes", "unchecked"})
public abstract class LightEngineSeamMixin extends LightEngine {
	/** The direction bits of a queue entry, see {@link LightEngine.QueueEntry}. */
	@Unique private static final long ALL_DIRECTIONS = 1008L;

	@Unique private @Nullable SeamLayout vanadium$layout;
	@Unique private boolean vanadium$layoutResolved;
	/** True while the current step of a propagation went across a seam. */
	@Unique private boolean vanadium$turned;
	@Unique private final int[] vanadium$owner = new int[3];
	@Unique private TerrainResolver vanadium$bindings;
	@Unique private TerrainResolver.Frame vanadium$source;
	@Unique private TerrainFrame vanadium$destination;
	@Unique private boolean vanadium$closedEdge;

	private LightEngineSeamMixin() {
		super(null, null);
	}

	@Inject(method = "propagateIncrease", at = @At("HEAD"), cancellable = true)
	private void vanadium$skipClearedIncrease(long fromNode, long increaseData, int fromLevel, CallbackInfo ci) {
		if (this.vanadium$skipSource(fromNode)) {
			ci.cancel();
		}
	}

	@Inject(method = "propagateDecrease", at = @At("HEAD"), cancellable = true)
	private void vanadium$skipClearedDecrease(long fromNode, long decreaseData, CallbackInfo ci) {
		if (this.vanadium$skipSource(fromNode)) {
			ci.cancel();
		}
	}

	@Unique
	private boolean vanadium$skipSource(long node) {
		vanadium$source = null;
		if (chunkSource.getLevel() instanceof ServerLevel level) {
			vanadium$bindings = TerrainBlockAccess.bindings(level);
			if (vanadium$bindings != null) {
				vanadium$source = vanadium$bindings.pageFrameAt(level.dimension(), BlockPos.getX(node), BlockPos.getZ(node));
				if (vanadium$source != null)
					return vanadium$bindings.owner(vanadium$source.coordinates().local(BlockPos.of(node))) != vanadium$source;
			}
		}
		return this.vanadium$outside(node);
	}

	@WrapOperation(
		method = {"propagateIncrease", "propagateDecrease"},
		at = @At(value = "INVOKE", target = "Lnet/minecraft/core/BlockPos;offset(JLnet/minecraft/core/Direction;)J")
	)
	private long vanadium$stepAcrossSeam(long node, Direction direction, Operation<Long> original) {
		long to = original.call(node, direction);
		vanadium$destination = null;
		vanadium$closedEdge = false;
		if (vanadium$source != null) {
			this.vanadium$turned = false;
			// Step in the initiating frame even when the neighbor is outside its horizontal slot.
			var cell = vanadium$source.coordinates().local(BlockPos.of(node).relative(direction));
			var owner = vanadium$bindings.owner(cell);
			if (owner == null || owner.container().dimension() != vanadium$source.container().dimension()) {
				vanadium$closedEdge = true;
				return to;
			}
			if (owner == vanadium$source) return to;
			vanadium$destination = owner.coordinates();
			return vanadium$destination.storage(cell).asLong();
		}
		this.vanadium$turned = this.vanadium$outside(to);
		return this.vanadium$turned ? BlockPos.asLong(this.vanadium$owner[0], this.vanadium$owner[1], this.vanadium$owner[2]) : to;
	}

	@ModifyExpressionValue(method = {"propagateIncrease", "propagateDecrease"}, at = {
		@At(value = "INVOKE", target = "Lnet/minecraft/world/level/lighting/BlockLightSectionStorage;storingLightForSection(J)Z"),
		@At(value = "INVOKE", target = "Lnet/minecraft/world/level/lighting/SkyLightSectionStorage;storingLightForSection(J)Z")
	})
	private boolean vanadium$canSpread(boolean resident) { return resident && !vanadium$closedEdge; }

	@ModifyArg(method = {"propagateIncrease", "propagateDecrease"}, at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/level/lighting/LightEngine$QueueEntry;increaseSkipOneDirection(IZLnet/minecraft/core/Direction;)J"), index = 2)
	private Direction vanadium$turnIncrease(Direction back) { return vanadium$returnDirection(back); }

	@ModifyArg(method = "propagateDecrease", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/level/lighting/LightEngine$QueueEntry;decreaseSkipOneDirection(ILnet/minecraft/core/Direction;)J"), index = 1)
	private Direction vanadium$turnDecrease(Direction back) { return vanadium$returnDirection(back); }

	@ModifyArg(method = "propagateDecrease", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/level/lighting/LightEngine$QueueEntry;increaseOnlyOneDirection(IZLnet/minecraft/core/Direction;)J"), index = 2)
	private Direction vanadium$turnPull(Direction back) { return vanadium$returnDirection(back); }

	@Unique private Direction vanadium$returnDirection(Direction direction) {
		return vanadium$destination == null ? direction : vanadium$source.coordinates().directionTo(vanadium$destination, direction);
	}

	@WrapOperation(method = "propagateIncrease", at = {
		@At(value = "INVOKE", target = "Lnet/minecraft/world/level/lighting/BlockLightEngine;shapeOccludes(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/core/Direction;)Z"),
		@At(value = "INVOKE", target = "Lnet/minecraft/world/level/lighting/SkyLightEngine;shapeOccludes(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/core/Direction;)Z")
	})
	private boolean vanadium$turnedOcclusion(@org.spongepowered.asm.mixin.injection.Coerce Object engine, BlockState from, BlockState to,
			Direction direction, Operation<Boolean> original) {
		if (vanadium$destination == null || vanadium$destination.face() == vanadium$source.coordinates().face() || isEmptyShape(to))
			return original.call(engine, from, to, direction);
		var rotation = SeamLayout.faceBlockRotation(vanadium$destination.face().ordinal(), vanadium$source.coordinates().face().ordinal());
		return Shapes.mergedFaceOccludes(isEmptyShape(from) ? Shapes.empty() : from.getOcclusionShape(),
			Shapes.rotate(to.getOcclusionShape(), rotation), direction);
	}

	@ModifyExpressionValue(
		method = {"propagateIncrease", "propagateDecrease"},
		at = {
			@At(value = "INVOKE", target = "Lnet/minecraft/world/level/lighting/LightEngine$QueueEntry;increaseSkipOneDirection(IZLnet/minecraft/core/Direction;)J"),
			@At(value = "INVOKE", target = "Lnet/minecraft/world/level/lighting/LightEngine$QueueEntry;decreaseSkipOneDirection(ILnet/minecraft/core/Direction;)J"),
			@At(value = "INVOKE", target = "Lnet/minecraft/world/level/lighting/LightEngine$QueueEntry;increaseOnlyOneDirection(IZLnet/minecraft/core/Direction;)J")
		}
	)
	private long vanadium$spreadAllWaysAfterSeam(long entry) {
		return this.vanadium$turned ? entry | ALL_DIRECTIONS : entry;
	}

	/**
	 * The sky engine fills empty sections under a step at a section edge. Its test for the edge uses the direction
	 * of the step, which is wrong after a seam. The owner face fills its own empty sections when its light changes.
	 */
	@Inject(method = "propagateFromEmptySections", at = @At("HEAD"), cancellable = true, require = 0)
	private void vanadium$noEmptySectionsAfterSeam(long toNode, Direction direction, int toLevel, boolean increase, int emptySectionsBelow, CallbackInfo ci) {
		if (this.vanadium$turned || vanadium$destination != null) {
			ci.cancel();
		}
	}

	/** True when the node is outside the wedge of its region, with the node it stands for in {@code vanadium$owner}. */
	@Unique
	private boolean vanadium$outside(long node) {
		SeamLayout layout = this.vanadium$layout();
		if (layout == null) {
			return false;
		}
		int x = BlockPos.getX(node);
		int y = BlockPos.getY(node);
		int z = BlockPos.getZ(node);
		if (!layout.inRegion(x, z)) {
			return false;
		}
		int up = y - layout.centerY;
		// Above both diagonals of its face, a node is surely in its wedge. This skips the full test on most nodes.
		if (up > Math.abs(x - layout.offsetX(layout.faceIndexAt(x))) && up > Math.abs(z)) {
			return false;
		}
		int[] owner = this.vanadium$owner;
		layout.ownerStorage(x, y, z, owner);
		return owner[0] != x || owner[1] != y || owner[2] != z;
	}

	@Unique
	private @Nullable SeamLayout vanadium$layout() {
		if (!this.vanadium$layoutResolved && this.chunkSource.getLevel() instanceof Level level) {
			this.vanadium$layout = SeamLayout.of(level);
			// The server layout is set when the cube world loads, and the client layout on join. Either can come after
			// the level exists.
			this.vanadium$layoutResolved = level instanceof ServerLevel serverLevel
				? this.vanadium$layout != null
					|| !(serverLevel.getChunkSource().getGenerator() instanceof NoiseBasedChunkGenerator generator && SeamLayout.isSeam(generator))
				: this.vanadium$layout != null || level.dimension() != Level.OVERWORLD && level.dimension() != Level.NETHER;
		}
		return this.vanadium$layout;
	}
}
