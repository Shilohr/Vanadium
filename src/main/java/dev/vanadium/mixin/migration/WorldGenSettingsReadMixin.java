package dev.vanadium.mixin.migration;

import com.mojang.serialization.DataResult;
import com.mojang.serialization.Dynamic;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.Registry;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.resources.RegistryOps;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;
import net.minecraft.world.level.storage.LevelStorageSource;
import net.minecraft.world.level.storage.LevelResource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** A missing registry entry or malformed settings must never silently select a different seed. */
@Mixin(LevelStorageSource.class)
public abstract class WorldGenSettingsReadMixin {
	@Redirect(method = "getLevelDataAndDimensions", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/level/storage/LevelStorageSource;readExistingSavedData(Lnet/minecraft/world/level/storage/LevelStorageSource$LevelStorageAccess;Lnet/minecraft/core/HolderGetter$Provider;Lnet/minecraft/world/level/saveddata/SavedDataType;)Lcom/mojang/serialization/DataResult;"))
	private static <T extends SavedData> DataResult<T> vanadium$requireSavedGeneration(
			LevelStorageSource.LevelStorageAccess access, HolderGetter.Provider registries, SavedDataType<T> type,
			LevelStorageSource.LevelStorageAccess outerAccess, Dynamic<?> levelData, WorldDataConfiguration config,
			Registry<LevelStem> dimensions, HolderLookup.Provider outerRegistries) {
		boolean managed = levelData.get("DataPacks").get("Enabled").asStream()
			.anyMatch(pack -> pack.asString("").equals("cubism") || pack.asString("").equals("vanadium_worlds"));
		if (!managed) return LevelStorageSource.readExistingSavedData(access, registries, type);
		try {
			var path = type.id().withSuffix(".dat").resolveAgainst(access.getLevelPath(LevelResource.DATA));
			var saved = NbtIo.readCompressed(path, NbtAccounter.unlimitedHeap()).getCompoundOrEmpty("data");
			var stems = saved.getCompoundOrEmpty("dimensions");
			var ops = RegistryOps.create(NbtOps.INSTANCE, registries);
			// Validate individually: the map codec can otherwise drop a failed non-overworld entry.
			for (String name : stems.keySet()) LevelStem.CODEC.parse(ops, stems.get(name)).getOrThrow();
			DataResult<T> result = LevelStorageSource.readExistingSavedData(access, registries, type);
			result.getOrThrow();
			return result;
		} catch (java.io.IOException | RuntimeException failure) {
			throw new IllegalStateException("Vanadium world-generation settings could not be decoded; world loading stopped", failure);
		}
	}
}
