package dev.vanadium.client.mixin.world;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import dev.vanadium.client.CrossingCarts;
import dev.vanadium.client.SeamClient;
import dev.vanadium.client.TerrainColumns;
import dev.vanadium.client.render.CubeSky;
import dev.vanadium.seam.SeamInteraction;
import dev.vanadium.cube.SeamLayout;
import dev.vanadium.terrain.TerrainResolver;
import dev.vanadium.terrain.TerrainView;
import org.jspecify.annotations.Nullable;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.vehicle.minecart.AbstractMinecart;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The ambient block tick plays the sounds and particles of blocks near the camera, such as flowing water, lava, fire
 * and torches. It picks positions around the camera in its own region, where the blocks of the next face are cleared
 * air outside the wedge. A position there now goes to the block that it stands for, and the sounds and particles of
 * that block move to where it shows, see {@link SoundEngineMixin} and {@link ParticleEngineMixin}.
 */
@Mixin(ClientLevel.class)
public abstract class ClientLevelMixin implements TerrainView.ClientLevelView, TerrainColumns.Holder {
	@Unique private final TerrainColumns vanadium$columns = new TerrainColumns();
	@Override public TerrainColumns vanadium$columns() { return vanadium$columns; }
	@Override public void vanadium$retainColumns(java.util.Set<Long> retained) {
		vanadium$columns.retain((ClientLevel) (Object) this, retained);
	}
	@Override public boolean vanadium$receiveColumn(ChunkPos pos, java.util.Optional<net.minecraft.network.protocol.game.ClientboundLevelChunkPacketData> data,
			java.util.List<dev.vanadium.terrain.TerrainLightView> light) {
		return vanadium$columns.put((ClientLevel) (Object) this, pos, data, light);
	}
	@Unique private volatile @Nullable TerrainResolver vanadium$bindings;
	@Override public @Nullable TerrainResolver vanadium$bindings() { return vanadium$bindings; }
	@Override public void vanadium$setBindings(@Nullable TerrainResolver bindings) { vanadium$bindings = bindings; }
	@Override public Iterable<Entity> vanadium$loadedEntities() { return ((ClientLevel) (Object) this).entitiesForRendering(); }
	@Override public void vanadium$recenterIfRiding(Entity root) {
		var player = Minecraft.getInstance().player;
		if (player != null && player.getRootVehicle() == root)
			((ClientLevel) (Object) this).getChunkSource().updateViewCenter(player.getBlockX() >> 4, player.getBlockZ() >> 4);
	}

	@WrapOperation(method = "tickWeatherEffects", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/multiplayer/ClientLevel;getRainLevel(F)F"))
	private float vanadium$nearbyParticles(ClientLevel level, float partial, Operation<Float> original) {
		if (!dev.vanadium.weather.WeatherWorld.active(level)) return original.call(level, partial);
		Minecraft client = Minecraft.getInstance();
		return dev.vanadium.client.render.CubeWeather.nearbyRain(level, client.gameRenderer.mainCamera().position(),
			client.options.weatherRadius().get());
	}

	@WrapOperation(method = "tickWeatherEffects", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/multiplayer/ClientLevel;getPrecipitationAt(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/biome/Biome$Precipitation;"))
	private net.minecraft.world.level.biome.Biome.Precipitation vanadium$particleIntensity(ClientLevel level, BlockPos pos,
			Operation<net.minecraft.world.level.biome.Biome.Precipitation> original,
			@Local net.minecraft.util.RandomSource random, @Local(ordinal = 0) float intensity) {
		if (dev.vanadium.weather.WeatherWorld.active(level)) {
			float local = dev.vanadium.weather.WeatherWorld.rainAt(level, Vec3.atCenterOf(pos));
			// The original attempt count is proportional to the neighborhood maximum squared.
			// Rejection sampling preserves each column's own particle and rain-sound frequency.
			if (random.nextFloat() * intensity * intensity >= local * local)
				return net.minecraft.world.level.biome.Biome.Precipitation.NONE;
		}
		return original.call(level, pos);
	}

	@ModifyReturnValue(method = "getPrecipitationAt", at = @At("RETURN"))
	private net.minecraft.world.level.biome.Biome.Precipitation vanadium$localPrecipitation(
			net.minecraft.world.level.biome.Biome.Precipitation original, BlockPos pos) {
		ClientLevel level = (ClientLevel) (Object) this;
		return dev.vanadium.weather.WeatherWorld.active(level)
			&& dev.vanadium.weather.WeatherWorld.rainAt(level, Vec3.atCenterOf(pos)) < 0.01F
			? net.minecraft.world.level.biome.Biome.Precipitation.NONE : original;
	}

	@Unique private final int[] vanadium$owner = new int[3];

	@WrapOperation(method = "doAnimateTick", at = @At(value = "INVOKE", target = "Lnet/minecraft/core/BlockPos$MutableBlockPos;set(III)Lnet/minecraft/core/BlockPos$MutableBlockPos;"))
	private BlockPos.MutableBlockPos vanadium$animateAcrossSeam(BlockPos.MutableBlockPos pos, int x, int y, int z, Operation<BlockPos.MutableBlockPos> original) {
		SeamLayout layout = SeamClient.layout;
		int[] owner = this.vanadium$owner;
		if (layout != null && layout.inRegion(x, z) && !layout.insideWedge(x, y, z) && layout.ownerStorage(x, y, z, owner)) {
			return original.call(pos, owner[0], owner[1], owner[2]);
		}
		return original.call(pos, x, y, z);
	}

	/** Lightning lights the sky under the weather. Over the air it fades with the rain, see {@link LevelRainMixin}. */
	@ModifyReturnValue(method = "getSkyFlashTime", at = @At("RETURN"))
	private int vanadium$flashUnderAir(int time) {
		return time <= 0 || !CubeSky.active() ? time : Math.round(time * (1.0F - CubeSky.fogClear()));
	}

	/** After the interpolation of the tick, see {@link CrossingCarts#coast} and {@link CrossingCarts#crossWhenThere}. */
	@Inject(method = "tickNonPassenger", require = 1, at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;commonTick()V", shift = At.Shift.AFTER))
	private void vanadium$coastCrossingCart(Entity entity, CallbackInfo ci) {
		if (entity instanceof AbstractMinecart cart) {
			CrossingCarts.coast(cart);
			CrossingCarts.crossWhenThere(cart);
		}
	}

	@Shadow private int serverSimulationDistance;

	/** An entity that dies on another face is in range where it shows, not where it is stored, so it falls over and turns red. */
	@ModifyReturnValue(method = "shouldTickDeath", at = @At("RETURN"))
	private boolean vanadium$deathAcrossSeam(boolean inRange, @Local(argsOnly = true) Entity entity) {
		SeamLayout layout = SeamClient.layout;
		Entity player = Minecraft.getInstance().player;
		if (inRange || layout == null || player == null) {
			return inRange;
		}
		Vec3 shown = SeamInteraction.intoRegionOf(layout, entity.position(), player.getX(), player.getZ());
		return ChunkPos.containing(BlockPos.containing(shown)).getChessboardDistance(player.chunkPosition()) <= this.serverSimulationDistance;
	}
}
