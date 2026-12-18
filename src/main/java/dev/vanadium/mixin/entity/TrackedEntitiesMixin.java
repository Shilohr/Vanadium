package dev.vanadium.mixin.entity;

import com.google.common.collect.ImmutableList;
import dev.vanadium.seam.TrackedEntities;
import java.util.List;
import net.minecraft.world.level.entity.EntityAccess;
import net.minecraft.world.level.entity.EntityLookup;
import net.minecraft.world.level.entity.PersistentEntitySectionManager;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(PersistentEntitySectionManager.class)
abstract class TrackedEntitiesMixin<T extends EntityAccess> implements TrackedEntities<T> {
	@Shadow @Final private EntityLookup<T> visibleEntityStorage;
	@Unique private @Nullable List<T> vanadium$snapshot;

	@Override public List<T> vanadium$trackedEntities() {
		if (vanadium$snapshot == null) vanadium$snapshot = ImmutableList.copyOf(visibleEntityStorage.getAllEntities());
		return vanadium$snapshot;
	}

	// Invalidate at the actual lookup write. Tracking callbacks can load chunks or run another lookup:
	// on start they run AFTER insertion, whereas on end they run BEFORE removal.
	@Inject(method = "startTracking", at = @At(value = "INVOKE", shift = At.Shift.AFTER,
		target = "Lnet/minecraft/world/level/entity/EntityLookup;add(Lnet/minecraft/world/level/entity/EntityAccess;)V"))
	private void vanadium$added(T entity, CallbackInfo ci) { vanadium$snapshot = null; }

	@Inject(method = "stopTracking", at = @At(value = "INVOKE", shift = At.Shift.AFTER,
		target = "Lnet/minecraft/world/level/entity/EntityLookup;remove(Lnet/minecraft/world/level/entity/EntityAccess;)V"))
	private void vanadium$removed(T entity, CallbackInfo ci) { vanadium$snapshot = null; }
}
