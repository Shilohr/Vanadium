package dev.vanadium.seam;

import dev.vanadium.mixin.entity.ServerEntityManagerAccessor;
import java.util.List;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityAccess;

/** Ordered membership at the start of a pass. Positions, passengers and effects are still read live. */
public interface TrackedEntities<T extends EntityAccess> {
	List<T> vanadium$trackedEntities();

	@SuppressWarnings("unchecked")
	static List<Entity> snapshot(ServerLevel level) {
		var manager = ((ServerEntityManagerAccessor) level).vanadium$entityManager();
		return ((TrackedEntities<Entity>) manager).vanadium$trackedEntities();
	}
}
