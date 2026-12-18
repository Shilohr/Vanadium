package dev.vanadium.seam;

import dev.vanadium.cube.SeamLayout;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Movement may reach the edge of downloaded terrain, but must not treat missing collision data as air. */
public final class SeamMovement {
	private SeamMovement() {}

	/**
	 * Shortens only the requested displacement, leaving momentum and real block collisions to vanilla. Testing the
	 * whole sweep also covers a fast step that enters a face's build height while still in the space region.
	 */
	public static Vec3 loadedMove(Entity entity, Vec3 movement) {
		if (!entity.level().isClientSide() || !entity.isLocalInstanceAuthoritative() || entity.noPhysics
			|| movement.lengthSqr() < 1.0E-12) return movement;
		SeamLayout layout = SeamLayout.of(entity.level());
		if (layout == null || !layout.hasSpace()) return movement;
		int region = layout.regionAt(entity.getBlockX(), entity.getBlockZ());
		if (region < 0) return movement;
		AABB box = entity.getBoundingBox().inflate(1.0E-5);
		if (ready(entity.level(), layout, region, box.expandTowards(movement))) return movement;
		if (!ready(entity.level(), layout, region, box)) return Vec3.ZERO;
		double low = 0, high = 1;
		for (int i = 0; i < 16; i++) {
			double middle = (low + high) * 0.5;
			if (ready(entity.level(), layout, region, box.expandTowards(movement.scale(middle)))) low = middle;
			else high = middle;
		}
		return movement.scale(low);
	}

	/** All chunks that can contribute physical blocks to this sweep, including blocks stored across a seam. */
	private static boolean ready(Level level, SeamLayout layout, int region, AABB box) {
		for (int face = 0; face < SeamLayout.FACES.length; face++) {
			int[] motion = layout.motion(region, face);
			AABB there = face == region ? box
				: new AABB(SeamInteraction.move(motion, box.getMinPosition()), SeamInteraction.move(motion, box.getMaxPosition()));
			if (there.maxY < level.getMinY() || there.minY >= level.getMaxY() + 1.0) continue;
			// Only the owning wedge has blocks. Clip by its widest cross-section inside this swept box.
			double up = Math.min(there.maxY, level.getMaxY() + 1.0) - layout.centerY;
			double half = Math.min(up, layout.spacing / 2.0);
			if (half < 0) continue;
			double offset = layout.offsetX(face);
			if (!chunksReady(level, Math.max(there.minX, offset - half), Math.min(there.maxX, offset + half),
				Math.max(there.minZ, -half), Math.min(there.maxZ, half))) return false;
		}
		// Space chunks can hold player-placed blocks too, within the ordinary storage build height.
		return region != SeamLayout.SPACE || box.maxY < level.getMinY() || box.minY >= level.getMaxY() + 1.0
			|| chunksReady(level, box.minX, box.maxX, box.minZ, box.maxZ);
	}

	private static boolean chunksReady(Level level, double minX, double maxX, double minZ, double maxZ) {
		if (minX > maxX || minZ > maxZ) return true;
		for (int x = Mth.floor(minX) >> 4; x <= Mth.floor(maxX) >> 4; x++) {
			for (int z = Mth.floor(minZ) >> 4; z <= Mth.floor(maxZ) >> 4; z++) {
				// ClientLevel.hasChunkAt is true even for the cache's empty placeholder.
				if (level.getChunkSource().getChunkNow(x, z) == null) return false;
			}
		}
		return true;
	}
}
