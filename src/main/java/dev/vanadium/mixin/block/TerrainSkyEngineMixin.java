package dev.vanadium.mixin.block;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.vanadium.terrain.TerrainBlockAccess;
import dev.vanadium.terrain.TerrainSky;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.lighting.ChunkSkyLightSources;
import net.minecraft.world.level.lighting.LightEngine;
import net.minecraft.world.level.lighting.SkyLightEngine;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

import java.util.LinkedHashMap;

@Mixin(SkyLightEngine.class)
@SuppressWarnings({"unchecked", "rawtypes"})
public abstract class TerrainSkyEngineMixin extends LightEngine {
	@Shadow @Final private static long REMOVE_SKY_SOURCE_ENTRY;
	@Shadow @Final private static long REMOVE_TOP_SKY_SOURCE_ENTRY;
	@Unique private final LinkedHashMap<Long, TerrainSky.Columns> vanadium$columns = new LinkedHashMap<>(32, .75f, true);

	private TerrainSkyEngineMixin() { super(null, null); }

	@ModifyReturnValue(method = "getChunkSources", at = @At("RETURN"))
	private ChunkSkyLightSources vanadium$sources(ChunkSkyLightSources vanilla, int x, int z) {
		if (vanilla == null || !(chunkSource.getLevel() instanceof ServerLevel level)) return vanilla;
		var bindings = TerrainBlockAccess.bindings(level);
		if (bindings == null || !bindings.hasPages()) return vanilla;
		var key = ChunkPos.pack(x, z);
		var view = vanadium$columns.get(key);
		if (view != null && view.bindings == bindings && view.vanilla == vanilla) return view;
		if (!TerrainSky.hasColumns(level, bindings, x, z)) return vanilla;
		view = new TerrainSky.Columns(level, bindings, new ChunkPos(x, z), vanilla);
		if (vanadium$columns.size() >= 128) vanadium$columns.pollFirstEntry();
		vanadium$columns.put(key, view);
		return view;
	}

	@WrapOperation(method = {"removeSourcesBelow", "checkNode"}, at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/level/lighting/SkyLightEngine;enqueueDecrease(JJ)V"))
	private void vanadium$removeAcrossBoundary(SkyLightEngine engine, long node, long entry, Operation<Void> enqueue) {
		if (entry == REMOVE_SKY_SOURCE_ENTRY && chunkSource.getLevel() instanceof ServerLevel level) {
			var bindings = TerrainBlockAccess.bindings(level);
			if (bindings != null) {
				var source = bindings.pageFrameAt(level.dimension(), BlockPos.getX(node), BlockPos.getZ(node));
				if (source != null && bindings.owner(source.coordinates().local(BlockPos.of(node).above())) != source)
					entry = REMOVE_TOP_SKY_SOURCE_ENTRY;
			}
		}
		enqueue.call(engine, node, entry);
	}
}
