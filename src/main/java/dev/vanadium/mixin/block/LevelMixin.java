package dev.vanadium.mixin.block;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.sugar.Local;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.vanadium.network.CubeNetworking;
import dev.vanadium.time.CubeTime;
import dev.vanadium.time.CubeTimeLevel;
import dev.vanadium.seam.SeamContact;
import dev.vanadium.seam.SeamInteraction;
import dev.vanadium.seam.SeamStates;
import dev.vanadium.cube.SeamLayout;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.BlockAndLightGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.SignalGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.TickingBlockEntity;
import net.minecraft.world.level.block.piston.MovingPistonBlock;
import net.minecraft.world.level.block.piston.PistonMovingBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Level.class)
public abstract class LevelMixin implements CubeTimeLevel, BlockAndLightGetter, SignalGetter {
	@Shadow
	private int skyDarken;

	@Unique
	private CubeTime.@Nullable State vanadium$cubeTime;

	@Override
	public CubeTime.@Nullable State vanadium$cubeTime() {
		return this.vanadium$cubeTime;
	}

	@Override
	public void vanadium$setCubeTime(CubeTime.State state) {
		this.vanadium$cubeTime = state;
	}

	@Override
	public int vanadium$skyDarken() {
		return this.skyDarken;
	}

	@Override
	public void vanadium$setSkyDarken(int skyDarken) {
		this.skyDarken = skyDarken;
	}

	/**
	 * A redstone signal read at a position outside its wedge is the signal of the block of the face that owns it,
	 * toward the direction turned into that face. Read through the turned state, a repeater, a lever or dust across
	 * the seam was air, as they cannot turn 90 degrees. The rest of vanilla redstone reads through these three.
	 */
	@Override
	public int getSignal(BlockPos pos, Direction direction) {
		BlockPos owner = this.vanadium$loadedOwner(pos);
		if (owner != null) {
			return this.getSignal(owner, SeamContact.turned((Level) (Object) this, pos, owner, direction));
		}
		// The body of SignalGetter.getSignal.
		BlockState state = this.getBlockState(pos);
		int signal = state.getSignal(this, pos, direction);
		return state.isRedstoneConductor(this, pos) ? Math.max(signal, this.getDirectSignalTo(pos)) : signal;
	}

	@Override
	public int getDirectSignal(BlockPos pos, Direction direction) {
		BlockPos owner = this.vanadium$loadedOwner(pos);
		return owner != null ? this.getDirectSignal(owner, SeamContact.turned((Level) (Object) this, pos, owner, direction))
			: this.getBlockState(pos).getDirectSignal(this, pos, direction);
	}

	@Override
	public int getControlInputSignal(BlockPos pos, Direction direction, boolean onlyDiodes) {
		BlockPos owner = this.vanadium$loadedOwner(pos);
		return owner != null ? this.getControlInputSignal(owner, SeamContact.turned((Level) (Object) this, pos, owner, direction), onlyDiodes)
			: SignalGetter.super.getControlInputSignal(pos, direction, onlyDiodes);
	}

	/** A daylight detector reads the sky of its own face. */
	@WrapOperation(method = "tickBlockEntities", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/block/entity/TickingBlockEntity;tick()V"))
	private void vanadium$tickAtLocalTime(TickingBlockEntity ticker, Operation<Void> original) {
		BlockPos pos = ticker.getPos();
		CubeTime.at((Level) (Object) this, pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5, () -> original.call(ticker));
	}

	/**
	 * Outside its wedge, a face region holds cleared air with no real light. Particles, mobs and entity rendering
	 * near a seam read the light there, so a read outside the wedge goes to the face that owns the position.
	 */
	@Override
	public int getBrightness(LightLayer layer, BlockPos pos) {
		return this.getLightEngine().getLayerListener(layer).getLightValue(this.vanadium$lightOwner(pos));
	}

	@Override
	public int getRawBrightness(BlockPos pos, int darkening) {
		return this.getLightEngine().getRawBrightness(this.vanadium$lightOwner(pos), darkening);
	}

	@Unique
	private BlockPos vanadium$lightOwner(BlockPos pos) {
		SeamLayout layout = SeamLayout.of((Level) (Object) this);
		if (layout == null || !layout.inRegion(pos.getX(), pos.getZ())) {
			return pos;
		}
		int up = pos.getY() - layout.centerY;
		// Above both diagonals of its face, a position is surely in its wedge. This skips the full test on most reads.
		if (up > Math.abs(pos.getX() - layout.offsetX(layout.faceIndexAt(pos.getX()))) && up > Math.abs(pos.getZ())) {
			return pos;
		}
		int[] owner = new int[3];
		layout.ownerStorage(pos.getX(), pos.getY(), pos.getZ(), owner);
		return owner[0] == pos.getX() && owner[1] == pos.getY() && owner[2] == pos.getZ() ? pos : new BlockPos(owner[0], owner[1], owner[2]);
	}

	@Unique
	private @Nullable SeamLayout vanadium$serverSeams;
	@Unique
	private boolean vanadium$seamsResolved;

	/**
	 * Outside its wedge, a face region holds cleared air. On the server, blocks there read as the blocks of the face
	 * that owns the position, turned into the frame of this region, so that block logic next to a seam sees the
	 * blocks across it. The client keeps the cleared air: its rendering, picking and collision read across the seam
	 * on their own. Only while the client predicts an item use does it read and write as the server does, or its
	 * prediction fails where the server succeeds, and the player gets no sound and no swing.
	 */
	@ModifyReturnValue(method = "getBlockState", at = @At("RETURN"))
	private BlockState vanadium$blockAcrossSeam(BlockState state, @Local(argsOnly = true) BlockPos pos) {
		BlockPos owner = this.vanadium$loadedOwner(pos);
		if (owner == null) {
			return state;
		}
		SeamLayout layout = this.vanadium$seams();
		return SeamStates.turn(layout, this.getBlockState(owner), layout.faceIndexAt(owner.getX()), layout.faceIndexAt(pos.getX()));
	}

	/**
	 * Fluids read across the seam on the client too. The player moves and swims on its own client, and the camera fog
	 * and the water sounds come from there. With the cleared air, a player who swam over the diagonal left the water
	 * and fell through the seam.
	 */
	@ModifyReturnValue(method = "getFluidState", at = @At("RETURN"))
	private FluidState vanadium$fluidAcrossSeam(FluidState fluid, @Local(argsOnly = true) BlockPos pos) {
		if (this.vanadium$loadedOwner(pos) != null) {
			return this.getBlockState(pos).getFluidState();
		}
		BlockPos owner = this.vanadium$clientOwner(pos);
		return owner == null ? fluid : this.getBlockState(owner).getFluidState();
	}

	/** The owner position of a position outside its wedge on the client, when its chunk is loaded, else null. */
	@Unique
	private @Nullable BlockPos vanadium$clientOwner(BlockPos pos) {
		Level level = (Level) (Object) this;
		return level.isClientSide() ? this.vanadium$loadedOwner(SeamLayout.of(level), pos) : null;
	}

	/**
	 * A block that block logic sets outside the wedge goes to the face that owns the position, turned into its frame.
	 * Where the turn is not possible, nothing changes.
	 */
	@Inject(method = "setBlock(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;II)Z", at = @At("HEAD"), cancellable = true)
	private void vanadium$setAcrossSeam(BlockPos pos, BlockState state, int flags, int limit, CallbackInfoReturnable<Boolean> cir) {
		if (this.vanadium$clientOutside(pos)) {
			cir.setReturnValue(false);
			return;
		}
		SeamLayout layout = this.vanadium$seams();
		if (layout == null || vanadium$surelyInside(layout, pos)) {
			return;
		}
		int[] owner = new int[3];
		if (!layout.ownerStorage(pos.getX(), pos.getY(), pos.getZ(), owner)
			|| owner[0] == pos.getX() && owner[1] == pos.getY() && owner[2] == pos.getZ()) {
			return;
		}
		BlockPos ownerPos = new BlockPos(owner[0], owner[1], owner[2]);
		int from = layout.faceIndexAt(pos.getX());
		int to = layout.faceIndexAt(ownerPos.getX());
		cir.setReturnValue(false);
		if (!this.vanadium$ownerLoaded(ownerPos) || SeamStates.unturnable(layout, this.getBlockState(ownerPos), to, from)
			|| SeamStates.unturnable(layout, state, from, to)) {
			return;
		}
		cir.setReturnValue(((Level) (Object) this).setBlock(ownerPos, SeamStates.turn(layout, state, from, to), flags, limit));
	}

	/**
	 * A piston sets a moving block and then its block entity at the destination. Across a seam, the block went to
	 * the owner face, and without its block entity it stayed there as an invisible block that cannot be broken. The
	 * block entity follows the block, with its direction and moved block turned into the owner frame.
	 */
	@Inject(method = "setBlockEntity", at = @At("HEAD"), cancellable = true)
	private void vanadium$movingBlockAcrossSeam(BlockEntity blockEntity, CallbackInfo ci) {
		if (this.vanadium$clientOutside(blockEntity.getBlockPos())) {
			ci.cancel();
			return;
		}
		if (!(blockEntity instanceof PistonMovingBlockEntity moving)) {
			return;
		}
		BlockPos pos = moving.getBlockPos();
		BlockPos owner = this.vanadium$loadedOwner(pos);
		if (owner == null) {
			if (this.vanadium$serverSeams != null && this.vanadium$nearSeam(pos)) {
				CubeNetworking.sendMovingBlock((ServerLevel) (Object) this, moving);
			}
			return;
		}
		ci.cancel();
		BlockState ownerState = this.getBlockState(owner);
		if (!ownerState.is(Blocks.MOVING_PISTON)) {
			return;
		}
		SeamLayout layout = this.vanadium$seams();
		int from = layout.faceIndexAt(pos.getX());
		int to = layout.faceIndexAt(owner.getX());
		((Level) (Object) this).setBlockEntity(MovingPistonBlock.newMovingBlockEntity(
			owner, ownerState, SeamStates.turn(layout, moving.getMovedState(), from, to),
			SeamInteraction.rotate(layout.motion(from, to), moving.getDirection()), moving.isExtending(), moving.isSourcePiston()
		));
	}

	/**
	 * A container or item frame that changes tells the comparators next to it, or one solid block further, in the
	 * horizontal directions of its face. Across a seam that position reads as the turned state, and a comparator cannot
	 * turn, so it was never told. The comparator of the owner face is told here. All six directions count: on the
	 * other face the horizontal of the comparator is turned. Positions that do not cross a seam stay with vanilla.
	 */
	@Inject(method = "updateNeighbourForOutputSignal", at = @At("TAIL"))
	private void vanadium$outputSignalAcrossSeam(BlockPos pos, Block changedBlock, CallbackInfo ci) {
		SeamLayout layout = this.vanadium$seams();
		if (layout == null) {
			return;
		}
		Level level = (Level) (Object) this;
		for (Direction direction : Direction.values()) {
			BlockPos near = pos.relative(direction);
			BlockPos nearOwner = this.vanadium$loadedOwner(layout, near);
			BlockPos nearReal = nearOwner == null ? near : nearOwner;
			if (nearOwner == null && !level.hasChunkAt(near)) {
				continue;
			}
			BlockState state = this.getBlockState(nearReal);
			if (state.is(Blocks.COMPARATOR)) {
				if (nearOwner != null) {
					level.neighborChanged(state, nearReal, changedBlock, null, false);
				}
			} else if (state.isRedstoneConductor(level, nearReal)) {
				BlockPos far = near.relative(direction);
				BlockPos farOwner = this.vanadium$loadedOwner(layout, far);
				if (nearOwner == null && farOwner == null) {
					continue;
				}
				BlockPos farReal = farOwner == null ? far : farOwner;
				BlockState farState = this.getBlockState(farReal);
				if (farState.is(Blocks.COMPARATOR)) {
					level.neighborChanged(farState, farReal, changedBlock, null, false);
				}
			}
		}
	}

	/**
	 * The client keeps cleared air outside the wedge, and the server never changes it. Block logic that the client runs
	 * itself, such as a piston move from a block event, would leave blocks there that show over the real ones.
	 */
	@Unique
	private boolean vanadium$clientOutside(BlockPos pos) {
		Level level = (Level) (Object) this;
		if (!level.isClientSide() || SeamInteraction.predicting()) {
			return false;
		}
		SeamLayout layout = SeamLayout.of(level);
		return layout != null && layout.inRegion(pos.getX(), pos.getZ()) && !layout.insideWedge(pos.getX(), pos.getY(), pos.getZ());
	}

	/** The owner position of a position outside its wedge on the server, when its chunk is loaded, else null. */
	@Unique
	private @Nullable BlockPos vanadium$loadedOwner(BlockPos pos) {
		return this.vanadium$loadedOwner(this.vanadium$seams(), pos);
	}

	@Unique
	private @Nullable BlockPos vanadium$loadedOwner(@Nullable SeamLayout layout, BlockPos pos) {
		if (layout == null || vanadium$surelyInside(layout, pos)) {
			return null;
		}
		int[] owner = new int[3];
		if (!layout.ownerStorage(pos.getX(), pos.getY(), pos.getZ(), owner)
			|| owner[0] == pos.getX() && owner[1] == pos.getY() && owner[2] == pos.getZ()) {
			return null;
		}
		BlockPos ownerPos = new BlockPos(owner[0], owner[1], owner[2]);
		return this.vanadium$ownerLoaded(ownerPos) ? ownerPos : null;
	}

	@Unique
	private boolean vanadium$ownerLoaded(BlockPos pos) {
		return ((Level) (Object) this).getChunkSource().getChunkNow(SectionPos.blockToSectionCoord(pos.getX()), SectionPos.blockToSectionCoord(pos.getZ())) != null;
	}

	/** True for positions in no region and for positions above both diagonals of their face, which skips most reads. */
	@Unique
	private static boolean vanadium$surelyInside(SeamLayout layout, BlockPos pos) {
		if (!layout.inRegion(pos.getX(), pos.getZ())) {
			return true;
		}
		return layout.pastWedge(layout.faceIndexAt(pos.getX()), pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5) < 0.0;
	}

	/** True inside a wedge when a piston line of 12 blocks can reach across a seam. */
	@Unique
	private boolean vanadium$nearSeam(BlockPos pos) {
		SeamLayout layout = this.vanadium$serverSeams;
		if (!layout.inRegion(pos.getX(), pos.getZ())) {
			return false;
		}
		return layout.pastWedge(layout.faceIndexAt(pos.getX()), pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5) >= -14.0;
	}

	@Unique
	private @Nullable SeamLayout vanadium$seams() {
		// The layout of a cube level is known once the level makes its random state. From then on, the answer is final.
		if (!this.vanadium$seamsResolved && (Object) this instanceof ServerLevel level) {
			this.vanadium$serverSeams = SeamLayout.of(level);
			this.vanadium$seamsResolved = this.vanadium$serverSeams != null
				|| !(level.getChunkSource().getGenerator() instanceof NoiseBasedChunkGenerator generator && SeamLayout.isSeam(generator));
		}
		if (this.vanadium$serverSeams == null && SeamInteraction.predicting() && ((Level) (Object) this).isClientSide()) {
			return SeamLayout.of((Level) (Object) this);
		}
		return this.vanadium$serverSeams;
	}
}
