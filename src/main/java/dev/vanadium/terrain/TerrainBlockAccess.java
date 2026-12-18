package dev.vanadium.terrain;

import dev.vanadium.seam.SeamStates;
import dev.vanadium.space.TerrainBlockGeometry;
import dev.vanadium.space.TerrainBlockReferences;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.piston.PistonMovingBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.ticks.LevelTicks;
import org.jspecify.annotations.Nullable;
import java.util.function.Function;

/** Server block access from a published page. A lookup itself does not acquire a chunk or a simulation ticket. */
public record TerrainBlockAccess(ServerLevel level, BlockPos pos, TerrainResolver.Frame source, TerrainResolver.@Nullable Frame owner) {
	/** Vanilla keeps the block and fluid queues separate even when both belong to the same cell. */
	public interface TickQueue<T> {
		void vanadium$routeTicks(ServerLevel source, Function<ServerLevel, LevelTicks<T>> queue);
	}

	public static @Nullable TerrainResolver bindings(Level level) {
		if (!(level instanceof ServerLevel serverLevel)) return null;
		var storage = TerrainStorage.of(serverLevel.getServer());
		return storage == null ? null : storage.bindings(serverLevel.dimension());
	}

	/** Null leaves an ordinary local operation with vanilla. A declared chart with no owner cannot accept writes. */
	public static @Nullable TerrainBlockAccess redirect(Level level, BlockPos pos) {
		var resolver = bindings(level);
		if (resolver == null) return null;
		var source = resolver.pageFrameAt(level.dimension(), pos);
		if (source == null) return null;
		if (source.container().minY() != level.getMinY() || source.container().maxY() != level.getMaxY())
			throw new IllegalStateException("Build height changed for published terrain: " + level.dimension().identifier());
		var cell = source.coordinates().local(pos);
		var owner = resolver.owner(cell);
		if (source == owner) return null;
		var serverLevel = (ServerLevel) level;
		if (owner == null) return new TerrainBlockAccess(serverLevel, pos, source, null);
		var target = owner.container();
		var other = serverLevel.getServer().getLevel(target.dimension());
		if (other == null || other.getMinY() != target.minY() || other.getMaxY() != target.maxY())
			throw new IllegalStateException("Terrain container unavailable or resized: " + target.dimension().identifier());
		return new TerrainBlockAccess(other, owner.coordinates().storage(cell), source, owner);
	}

	public BlockState readBlock() {
		if (owner == null) return Blocks.VOID_AIR.defaultBlockState();
		return SeamStates.turn(level.getBlockState(pos), owner.coordinates().face().ordinal(), source.coordinates().face().ordinal());
	}

	public FluidState readFluid() {
		return owner == null ? Fluids.EMPTY.defaultFluidState() : level.getFluidState(pos);
	}

	public @Nullable BlockEntity readBlockEntity() {
		return owner == null ? null : level.getBlockEntity(pos);
	}

	public Direction directionToOwner(Direction direction) {
		return source.coordinates().directionTo(owner.coordinates(), direction);
	}

	public BlockState stateToOwner(BlockState state) {
		return SeamStates.turn(state, source.coordinates().face().ordinal(), owner.coordinates().face().ordinal());
	}

	public boolean writeBlock(BlockState state, int flags, int limit) {
		if (owner == null) return false;
		int from = source.coordinates().face().ordinal(), to = owner.coordinates().face().ordinal();
		var existing = level.getBlockState(pos);
		if (!existing.isAir() && SeamStates.turn(existing, to, from).isAir()) return false;
		var turned = stateToOwner(state);
		return (state.isAir() || !turned.isAir()) && level.setBlock(pos, turned, flags, limit);
	}

	public void setBlockEntity(BlockEntity entity) {
		if (owner == null) throw new IllegalStateException("No page for block entity at " + entity.getBlockPos());
		var state = level.getBlockState(pos);
		if (!entity.getType().isValid(state)) return; // Its originating write may have been rejected.
		var data = TerrainBlockReferences.inherit(entity.saveWithFullMetadata(level.registryAccess()),
			source.container().dimension(), level.dimension(), link -> {
				var storage = TerrainStorage.of(level.getServer()).bindings(link.dimension());
				if (storage == null) return link;
				var route = storage.route(link);
				return route == null ? link : route.destination();
			});
		data = TerrainBlockGeometry.remap(data, source.coordinates(), owner.coordinates());
		if (entity instanceof PistonMovingBlockEntity moving) {
			data.store("facing", Direction.LEGACY_ID_CODEC, directionToOwner(moving.getDirection()));
			data.store("blockState", BlockState.CODEC, stateToOwner(moving.getMovedState()));
		}
		data.putInt("x", pos.getX());
		data.putInt("y", pos.getY());
		data.putInt("z", pos.getZ());
		var relocated = BlockEntity.loadStatic(pos, state, data, level.registryAccess());
		if (relocated == null) throw new IllegalStateException("Invalid relocated block entity at " + pos);
		level.setBlockEntity(relocated);
		relocated.setChanged();
	}
}
