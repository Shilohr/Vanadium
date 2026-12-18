package dev.vanadium.mixin.block;

import dev.vanadium.terrain.TerrainBlockAccess;
import dev.vanadium.terrain.TerrainSkyData;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.storage.SerializableChunkData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(SerializableChunkData.class)
public abstract class TerrainSkySaveMixin implements TerrainSkyData.Saved {
	@Unique private TerrainSkyData vanadium$sky;
	@Override public void vanadium$captureSky(TerrainSkyData sky) { vanadium$sky = sky; }

	@Inject(method = "copyOf", at = @At("RETURN"))
	private static void vanadium$capture(ServerLevel level, ChunkAccess chunk, CallbackInfoReturnable<SerializableChunkData> ci) {
		var bindings = TerrainBlockAccess.bindings(level);
		if (bindings == null || !bindings.hasPages() || !(chunk instanceof LevelChunk)) return;
		var snapshot = ci.getReturnValue();
		((TerrainSkyData.Saved) (Object) snapshot).vanadium$captureSky(TerrainSkyData.capture(level, bindings, snapshot));
	}

	@Inject(method = "write", at = @At("RETURN"))
	private void vanadium$publish(CallbackInfoReturnable<CompoundTag> ci) {
		if (vanadium$sky != null) vanadium$sky.writeTo(ci.getReturnValue());
	}
}
