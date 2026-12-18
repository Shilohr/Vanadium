package dev.vanadium.mixin.space;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import dev.vanadium.space.TerrainTickOrder;
import java.util.Optional;
import net.minecraft.world.ticks.SavedTick;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(SavedTick.class)
public abstract class SavedTickOrderMixin implements TerrainTickOrder.Recorded {
	@Unique private @Nullable Long vanadium$order;
	@Override public @Nullable Long vanadium$order() { return vanadium$order; }
	@Override public void vanadium$setOrder(long order) { vanadium$order = order; }

	@ModifyReturnValue(method = "codec", at = @At("RETURN"))
	private static <T> Codec<SavedTick<T>> vanadium$optionalOrder(Codec<SavedTick<T>> vanilla) {
		var fields = vanilla instanceof MapCodec.MapCodecCodec<SavedTick<T>> map ? map.codec() : MapCodec.assumeMapUnsafe(vanilla);
		return Codec.mapPair(fields, Codec.LONG.optionalFieldOf("vanadium:sub_tick_order")).xmap(pair -> {
			var tick = pair.getFirst();
			pair.getSecond().ifPresent(TerrainTickOrder.record(tick)::vanadium$setOrder);
			return tick;
		}, tick -> Pair.of(tick, Optional.ofNullable(TerrainTickOrder.record(tick).vanadium$order()))).codec();
	}
}
