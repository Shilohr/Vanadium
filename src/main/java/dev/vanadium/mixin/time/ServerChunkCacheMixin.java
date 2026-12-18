package dev.vanadium.mixin.time;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.vanadium.time.CubeTime;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.level.NaturalSpawner;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

/** Monsters spawn by the darkness of the local time of their chunk. */
@Mixin(ServerChunkCache.class)
public abstract class ServerChunkCacheMixin {
	@Shadow
	@Final
	ServerLevel level;

	@Inject(method = "blockChanged", at = @At("TAIL"))
	private void vanadium$changedTerrainView(net.minecraft.core.BlockPos pos, CallbackInfo ci) {
		dev.vanadium.terrain.TerrainStorage.changed(level, net.minecraft.world.level.ChunkPos.containing(pos), false);
	}

	@Inject(method = "lambda$onLightUpdate$0", at = @At("HEAD"))
	private void vanadium$changedTerrainLight(net.minecraft.core.SectionPos section, net.minecraft.world.level.LightLayer layer, CallbackInfo ci) {
		dev.vanadium.terrain.TerrainStorage.changed(level, section.chunk(), true);
	}

	@WrapMethod(method = "tickSpawningChunk")
	private void vanadium$spawnAtLocalTime(LevelChunk chunk, List<MobCategory> categories, NaturalSpawner.SpawnState state, Operation<Void> original) {
		CubeTime.at(this.level, chunk.getPos().getMiddleBlockX(), chunk.getMaxY(), chunk.getPos().getMiddleBlockZ(), () -> original.call(chunk, categories, state));
	}
}
