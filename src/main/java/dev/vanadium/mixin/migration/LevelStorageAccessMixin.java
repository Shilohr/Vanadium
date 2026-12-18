package dev.vanadium.mixin.migration;

import com.mojang.serialization.Dynamic;
import dev.vanadium.migration.WorldMigration;
import java.io.IOException;
import java.nio.file.Path;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.storage.LevelStorageSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(LevelStorageSource.LevelStorageAccess.class)
public abstract class LevelStorageAccessMixin {
	@Shadow public abstract Path getLevelPath(LevelResource resource);
	@Shadow public abstract void close() throws IOException;
	@Unique private boolean vanadium$migrated;

	@Inject(method = "getUnfixedDataTag", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/level/storage/LevelStorageSource$LevelStorageAccess;checkLock()V", shift = At.Shift.AFTER))
	private void vanadium$migrateBeforeLoad(boolean fallback, CallbackInfoReturnable<Dynamic<?>> cir) {
		if (this.vanadium$migrated) return;
		try {
			WorldMigration.prepare(this.getLevelPath(LevelResource.ROOT));
			this.vanadium$migrated = true;
		} catch (IOException | RuntimeException failure) {
			try { this.close(); } catch (IOException suppressed) { failure.addSuppressed(suppressed); }
			// A runtime failure must not enter vanilla's level.dat_old / random-generation fallback.
			throw new IllegalStateException("Vanadium migration failed; world loading stopped. Retained originals and recovery journal: "
				+ this.getLevelPath(LevelResource.ROOT).resolve(".vanadium-migration/v1"), failure);
		}
	}
}
