package dev.vanadium.mixin.space;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.vanadium.space.BodyChunkGenerator;
import dev.vanadium.space.SolarWorld;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ImposterProtoChunk;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;
import net.minecraft.world.level.chunk.storage.SerializableChunkData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(SerializableChunkData.class)
public abstract class RemnantStructureDataMixin {
	@Shadow public abstract CompoundTag structureData();
	@Shadow public abstract ChunkStatus chunkStatus();

	@WrapMethod(method = "read")
	private ProtoChunk vanadium$restoreStructureLinks(ServerLevel level, PoiManager poi, RegionStorageInfo info,
			ChunkPos pos, Operation<ProtoChunk> original) {
		var world = level.getChunkSource().getGenerator() instanceof BodyChunkGenerator ? SolarWorld.of(level.getServer()) : null;
		boolean restored = world != null && world.terrain().upgradeStructures(level, pos, chunkStatus(), structureData());
		var chunk = original.call(level, poi, info, pos);
		if (restored) {
			ChunkAccess writable = chunk instanceof ImposterProtoChunk imposter ? imposter.getWrapped() : chunk;
			writable.markUnsaved();
		}
		return chunk;
	}

	@Inject(method = "copyOf", at = @At("RETURN"))
	private static void vanadium$recordStructureVersion(ServerLevel level, ChunkAccess chunk, CallbackInfoReturnable<SerializableChunkData> cir) {
		if (level.getChunkSource().getGenerator() instanceof BodyChunkGenerator body) {
			var world = SolarWorld.of(level.getServer());
			var data = cir.getReturnValue();
			if (world != null) world.terrain().stampStructures(body, data.chunkStatus(), data.structureData());
		}
	}
}
