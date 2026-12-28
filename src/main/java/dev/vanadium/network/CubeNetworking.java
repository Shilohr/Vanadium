package dev.vanadium.network;

import dev.vanadium.VanadiumMod;
import dev.vanadium.seam.ItemAim;
import dev.vanadium.terrain.TerrainView;
import dev.vanadium.worldgen.CubeSettings;
import dev.vanadium.worldgen.PlanetMap;
import dev.vanadium.cube.SeamLayout;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.PlayerLookup;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import io.netty.buffer.ByteBuf;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.piston.PistonMovingBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;

public final class CubeNetworking {
	private CubeNetworking() {}

	public record RegionalWeatherPayload(String body, long age, boolean cycling, byte[] data) implements CustomPacketPayload {
		public static final Type<RegionalWeatherPayload> TYPE = new Type<>(Identifier.fromNamespaceAndPath("vanadium_worlds", "regional_weather_v2"));
		public static final StreamCodec<RegistryFriendlyByteBuf, RegionalWeatherPayload> CODEC = StreamCodec.composite(
			ByteBufCodecs.stringUtf8(64), RegionalWeatherPayload::body, ByteBufCodecs.LONG, RegionalWeatherPayload::age, ByteBufCodecs.BOOL, RegionalWeatherPayload::cycling,
			ByteBufCodecs.byteArray(dev.vanadium.weather.WeatherGrid.PACKET_BYTES), RegionalWeatherPayload::data, RegionalWeatherPayload::new);
		@Override public Type<RegionalWeatherPayload> type() { return TYPE; }
	}

	/** Planet weather also reaches observers in the lunar dimension. */
	public record PlanetWeatherPayload(float rain, float thunder) implements CustomPacketPayload {
		public static final Type<PlanetWeatherPayload> TYPE = new Type<>(Identifier.fromNamespaceAndPath("vanadium_worlds", "planet_weather"));
		public static final StreamCodec<RegistryFriendlyByteBuf, PlanetWeatherPayload> CODEC = StreamCodec.composite(
			ByteBufCodecs.FLOAT, PlanetWeatherPayload::rain, ByteBufCodecs.FLOAT, PlanetWeatherPayload::thunder, PlanetWeatherPayload::new);
		@Override public Type<PlanetWeatherPayload> type() { return TYPE; }
	}

	/** Sent immediately before a dimension handoff so the client can carry its inertial camera. */
	public record BodyTransferPayload(String body, double ticks, Vec3 position, Vec3 velocity) implements CustomPacketPayload {
		public static final Type<BodyTransferPayload> TYPE = new Type<>(Identifier.fromNamespaceAndPath("vanadium_worlds", "body_transfer"));
		public static final StreamCodec<RegistryFriendlyByteBuf, BodyTransferPayload> CODEC = StreamCodec.composite(
			ByteBufCodecs.stringUtf8(64), BodyTransferPayload::body, ByteBufCodecs.DOUBLE, BodyTransferPayload::ticks,
			Vec3.STREAM_CODEC, BodyTransferPayload::position, Vec3.STREAM_CODEC, BodyTransferPayload::velocity, BodyTransferPayload::new);
		@Override public Type<BodyTransferPayload> type() { return TYPE; }
	}

	public record SolarPayload(String state, double clock) implements CustomPacketPayload {
		public static final Type<SolarPayload> TYPE = new Type<>(Identifier.fromNamespaceAndPath("vanadium_worlds", "solar_v1"));
		public static final StreamCodec<RegistryFriendlyByteBuf, SolarPayload> CODEC = StreamCodec.composite(
			ByteBufCodecs.stringUtf8(dev.vanadium.space.simulation.SimulationJson.MAX_BYTES), SolarPayload::state,
			ByteBufCodecs.DOUBLE, SolarPayload::clock, SolarPayload::new);
		@Override public Type<SolarPayload> type() { return TYPE; }
	}

	public record CelestialPayload(int radius, int rounding, long seed, double yearDays, double phaseDays,
			dev.vanadium.space.LunarOrbit moon, int rotationPeriodScale) implements CustomPacketPayload {
		public static final Type<CelestialPayload> TYPE = new Type<>(Identifier.fromNamespaceAndPath("vanadium_worlds", "celestial_v3"));
		private static final StreamCodec<RegistryFriendlyByteBuf, dev.vanadium.space.LunarOrbit> MOON_CODEC = StreamCodec.composite(
			ByteBufCodecs.VAR_INT, dev.vanadium.space.LunarOrbit::radius, ByteBufCodecs.VAR_INT, dev.vanadium.space.LunarOrbit::rounding,
			ByteBufCodecs.DOUBLE, dev.vanadium.space.LunarOrbit::distance, dev.vanadium.space.LunarOrbit::new);
		public static final StreamCodec<RegistryFriendlyByteBuf, CelestialPayload> CODEC = StreamCodec.composite(
			ByteBufCodecs.VAR_INT, CelestialPayload::radius, ByteBufCodecs.VAR_INT, CelestialPayload::rounding,
			ByteBufCodecs.LONG, CelestialPayload::seed, ByteBufCodecs.DOUBLE, CelestialPayload::yearDays,
			ByteBufCodecs.DOUBLE, CelestialPayload::phaseDays, MOON_CODEC, CelestialPayload::moon,
			ByteBufCodecs.VAR_INT, CelestialPayload::rotationPeriodScale, CelestialPayload::new);
		@Override public Type<CelestialPayload> type() { return TYPE; }
	}

	/** Camera eye offset for exactly one vanilla item-use sequence. */
	public record ItemEyePayload(int sequence, Vec3 offset) implements CustomPacketPayload {
		public static final Type<ItemEyePayload> TYPE = new Type<>(Identifier.fromNamespaceAndPath(VanadiumMod.MOD_ID, "item_eye"));
		public static final StreamCodec<RegistryFriendlyByteBuf, ItemEyePayload> CODEC = StreamCodec.composite(
			ByteBufCodecs.VAR_INT, ItemEyePayload::sequence,
			Vec3.STREAM_CODEC, ItemEyePayload::offset,
			ItemEyePayload::new
		);

		@Override
		public Type<ItemEyePayload> type() {
			return TYPE;
		}
	}

	/** Geometry not carried by the simulation snapshot, sent once on join. */
	public record PlanetLayersPayload(String id, int deepslate, int core) implements CustomPacketPayload {
		public static final Type<PlanetLayersPayload> TYPE = new Type<>(Identifier.fromNamespaceAndPath(VanadiumMod.MOD_ID, "planet_layers"));
		public static final StreamCodec<RegistryFriendlyByteBuf, PlanetLayersPayload> CODEC = StreamCodec.composite(
			ByteBufCodecs.stringUtf8(64), PlanetLayersPayload::id, ByteBufCodecs.VAR_INT, PlanetLayersPayload::deepslate,
			ByteBufCodecs.VAR_INT, PlanetLayersPayload::core, PlanetLayersPayload::new);
		@Override public Type<PlanetLayersPayload> type() { return TYPE; }
	}

	/** The shape of the Overworld cube and whether the Nether is a cube too. */
	public record SeamPayload(int diameterChunks, int edgeRounding, int deepslateDepth, int coreDepth, boolean cubeNether) implements CustomPacketPayload {
		public static final Type<SeamPayload> TYPE = new Type<>(Identifier.fromNamespaceAndPath(VanadiumMod.MOD_ID, "seam"));
		public static final StreamCodec<RegistryFriendlyByteBuf, SeamPayload> CODEC = StreamCodec.composite(
			ByteBufCodecs.VAR_INT, SeamPayload::diameterChunks,
			ByteBufCodecs.VAR_INT, SeamPayload::edgeRounding,
			ByteBufCodecs.VAR_INT, SeamPayload::deepslateDepth,
			ByteBufCodecs.VAR_INT, SeamPayload::coreDepth,
			ByteBufCodecs.BOOL, SeamPayload::cubeNether,
			SeamPayload::new
		);

		@Override
		public Type<SeamPayload> type() {
			return TYPE;
		}
	}

	private static final StreamCodec<RegistryFriendlyByteBuf, int[]> SURFACE_KEYS = new StreamCodec<>() {
		@Override public int[] decode(RegistryFriendlyByteBuf buf) { return buf.readVarIntArray(32); }
		@Override public void encode(RegistryFriendlyByteBuf buf, int[] ids) {
			if (ids.length > 32) throw new IllegalArgumentException("Surface request size");
			buf.writeVarIntArray(ids);
		}
	};

	public record SurfaceRequestPayload(String body, int[] keys) implements CustomPacketPayload {
		public static final Type<SurfaceRequestPayload> TYPE = new Type<>(Identifier.fromNamespaceAndPath("vanadium_worlds", "surface_request_v2"));
		public static final StreamCodec<RegistryFriendlyByteBuf, SurfaceRequestPayload> CODEC =
			StreamCodec.composite(ByteBufCodecs.stringUtf8(64), SurfaceRequestPayload::body, SURFACE_KEYS, SurfaceRequestPayload::keys, SurfaceRequestPayload::new);
		@Override public Type<SurfaceRequestPayload> type() { return TYPE; }
	}

	public record SurfaceInvalidPayload(String body, int[] keys) implements CustomPacketPayload {
		public static final Type<SurfaceInvalidPayload> TYPE = new Type<>(Identifier.fromNamespaceAndPath("vanadium_worlds", "surface_invalid_v2"));
		public static final StreamCodec<RegistryFriendlyByteBuf, SurfaceInvalidPayload> CODEC =
			StreamCodec.composite(ByteBufCodecs.stringUtf8(64), SurfaceInvalidPayload::body, SURFACE_KEYS, SurfaceInvalidPayload::keys, SurfaceInvalidPayload::new);
		@Override public Type<SurfaceInvalidPayload> type() { return TYPE; }
	}

	public record SurfaceTilePayload(String body, int key, byte[] data) implements CustomPacketPayload {
		public static final Type<SurfaceTilePayload> TYPE = new Type<>(Identifier.fromNamespaceAndPath("vanadium_worlds", "surface_tile_v2"));
		public static final StreamCodec<RegistryFriendlyByteBuf, SurfaceTilePayload> CODEC = StreamCodec.composite(
			ByteBufCodecs.stringUtf8(64), SurfaceTilePayload::body, ByteBufCodecs.VAR_INT, SurfaceTilePayload::key, ByteBufCodecs.byteArray(dev.vanadium.worldgen.PlanetSurface.TILE_BYTES),
			SurfaceTilePayload::data, SurfaceTilePayload::new);
		@Override public Type<SurfaceTilePayload> type() { return TYPE; }
	}

	/** The initial six surface tiles, see {@link dev.vanadium.worldgen.PlanetMap}. */
	public record PlanetPayload(byte[] data) implements CustomPacketPayload {
		public static final Type<PlanetPayload> TYPE = new Type<>(Identifier.fromNamespaceAndPath(VanadiumMod.MOD_ID, "planet_surface_v1"));
		public static final StreamCodec<RegistryFriendlyByteBuf, PlanetPayload> CODEC = StreamCodec.composite(
			ByteBufCodecs.byteArray(6 * dev.vanadium.worldgen.PlanetSurface.TILE_BYTES), PlanetPayload::data,
			PlanetPayload::new
		);

		@Override
		public Type<PlanetPayload> type() {
			return TYPE;
		}
	}

	/**
	 * A moving piston block next to a seam. The client runs piston moves itself, but it does not see the blocks across a
	 * seam, so it cannot make the moving blocks that come from or go to the next face.
	 */
	public record MovingBlockPayload(BlockPos pos, BlockState pistonState, BlockState movedState, Direction direction, boolean extending, boolean source)
		implements CustomPacketPayload {
		public static final Type<MovingBlockPayload> TYPE = new Type<>(Identifier.fromNamespaceAndPath(VanadiumMod.MOD_ID, "moving_block"));
		private static final StreamCodec<ByteBuf, BlockState> STATE = ByteBufCodecs.idMapper(Block.BLOCK_STATE_REGISTRY::byIdOrThrow, Block.BLOCK_STATE_REGISTRY::getIdOrThrow);
		public static final StreamCodec<RegistryFriendlyByteBuf, MovingBlockPayload> CODEC = StreamCodec.composite(
			BlockPos.STREAM_CODEC, MovingBlockPayload::pos,
			STATE, MovingBlockPayload::pistonState,
			STATE, MovingBlockPayload::movedState,
			Direction.STREAM_CODEC, MovingBlockPayload::direction,
			ByteBufCodecs.BOOL, MovingBlockPayload::extending,
			ByteBufCodecs.BOOL, MovingBlockPayload::source,
			MovingBlockPayload::new
		);

		@Override
		public Type<MovingBlockPayload> type() {
			return TYPE;
		}
	}

	private record PendingMovingBlock(ServerLevel level, MovingBlockPayload payload) {}

	private static final List<PendingMovingBlock> PENDING_MOVING_BLOCKS = new ArrayList<>();

	/**
	 * Sends the moving block at the end of the level tick. The piston block event goes out when it runs, and the client
	 * runs the move itself, which ends or removes the moving blocks that it finds in front of the piston. A moving block
	 * that came before the event would be lost.
	 */
	public static void sendMovingBlock(ServerLevel level, PistonMovingBlockEntity moving) {
		PENDING_MOVING_BLOCKS.add(new PendingMovingBlock(level, new MovingBlockPayload(
			moving.getBlockPos(), moving.getBlockState(), moving.getMovedState(), moving.getDirection(), moving.isExtending(), moving.isSourcePiston()
		)));
	}

	public static void register() {
		VersionHandshake.registerServer();
		PayloadTypeRegistry.clientboundPlay().register(TerrainView.Update.TYPE, TerrainView.Update.CODEC);
		PayloadTypeRegistry.clientboundPlay().register(TerrainView.Column.TYPE, TerrainView.Column.CODEC);
		PayloadTypeRegistry.clientboundPlay().register(TerrainView.Handoff.TYPE, TerrainView.Handoff.CODEC);
		PayloadTypeRegistry.clientboundPlay().register(dev.vanadium.terrain.TerrainObserver.TYPE, dev.vanadium.terrain.TerrainObserver.CODEC);
		ServerTickEvents.END_LEVEL_TICK.register(level -> {
			for (var player : level.players()) ((TerrainView.Connection) player.connection).vanadium$terrainView().update(player);
		});
		// Player removal owns the tickets. Netty's disconnect callback can execute tasks inline during shutdown.
		ServerPlayerEvents.LEAVE.register(player -> ((TerrainView.Connection) player.connection).vanadium$terrainView().release());
		ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
			for (var player : server.getPlayerList().getPlayers())
				((TerrainView.Connection) player.connection).vanadium$terrainView().release();
		});
		net.fabricmc.fabric.api.entity.event.v1.ServerEntityLevelChangeEvents.AFTER_PLAYER_CHANGE_LEVEL.register((player, from, to) ->
			((TerrainView.Connection) player.connection).vanadium$terrainView().update(player));
		PayloadTypeRegistry.serverboundPlay().register(ItemEyePayload.TYPE, ItemEyePayload.CODEC);
		ServerPlayNetworking.registerGlobalReceiver(ItemEyePayload.TYPE, (payload, context) ->
			((ItemAim.Receiver) context.player().connection).vanadium$receiveItemEye(payload));
		PayloadTypeRegistry.clientboundPlay().register(SeamPayload.TYPE, SeamPayload.CODEC);
		PayloadTypeRegistry.clientboundPlay().register(PlanetLayersPayload.TYPE, PlanetLayersPayload.CODEC);
		PayloadTypeRegistry.clientboundPlay().register(CelestialPayload.TYPE, CelestialPayload.CODEC);
		PayloadTypeRegistry.clientboundPlay().register(SolarPayload.TYPE, SolarPayload.CODEC);
		PayloadTypeRegistry.clientboundPlay().register(PlanetWeatherPayload.TYPE, PlanetWeatherPayload.CODEC);
		PayloadTypeRegistry.clientboundPlay().register(RegionalWeatherPayload.TYPE, RegionalWeatherPayload.CODEC);
		PayloadTypeRegistry.clientboundPlay().register(BodyTransferPayload.TYPE, BodyTransferPayload.CODEC);
		PayloadTypeRegistry.clientboundPlay().register(MovingBlockPayload.TYPE, MovingBlockPayload.CODEC);
		PayloadTypeRegistry.clientboundPlay().register(PlanetPayload.TYPE, PlanetPayload.CODEC);
		PayloadTypeRegistry.clientboundPlay().register(SurfaceTilePayload.TYPE, SurfaceTilePayload.CODEC);
		PayloadTypeRegistry.clientboundPlay().register(SurfaceInvalidPayload.TYPE, SurfaceInvalidPayload.CODEC);
		PayloadTypeRegistry.serverboundPlay().register(SurfaceRequestPayload.TYPE, SurfaceRequestPayload.CODEC);
		ServerPlayNetworking.registerGlobalReceiver(SurfaceRequestPayload.TYPE, (payload, context) ->
			dev.vanadium.worldgen.PlanetSurfaceStore.request(context.player(), payload.body(), payload.keys()));
		net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents.CHUNK_LOAD.register((level, chunk, generated) ->
			dev.vanadium.worldgen.PlanetSurfaceStore.loaded(level, chunk));
		net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents.CHUNK_UNLOAD.register((level, chunk) ->
			dev.vanadium.worldgen.PlanetSurfaceStore.unloading(level, chunk));
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> PlanetMap.clear());
		ServerLifecycleEvents.SERVER_STOPPING.register(dev.vanadium.weather.WeatherWorld::stop);

		ServerTickEvents.END_LEVEL_TICK.register(level -> {
			dev.vanadium.worldgen.PlanetSurfaceStore.tick(level);
			if (level.dimension() == Level.OVERWORLD && level.getGameTime() % 10 == 0 && SeamLayout.of(level) != null) {
				var weather = new PlanetWeatherPayload(level.getRainLevel(1), level.getThunderLevel(1));
				for (ServerPlayer player : level.getServer().getPlayerList().getPlayers()) ServerPlayNetworking.send(player, weather);
			}
			if (PENDING_MOVING_BLOCKS.isEmpty()) {
				return;
			}
			PENDING_MOVING_BLOCKS.removeIf(pending -> {
				if (pending.level() != level) {
					return false;
				}
				for (ServerPlayer player : PlayerLookup.tracking(level, pending.payload().pos())) {
					ServerPlayNetworking.send(player, pending.payload());
				}
				return true;
			});
		});

		ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
			if (SeamLayout.of(server.overworld()) != null) {
				CubeSettings settings = CubeSettings.of(server.overworld().getChunkSource().getGenerator());
				ServerLevel nether = server.getLevel(Level.NETHER);
				sender.sendPacket(new SeamPayload(settings.diameterChunks(), settings.edgeRounding(), settings.layerDepths()[0], settings.layerDepths()[1], nether != null && SeamLayout.of(nether) != null));
				var system = dev.vanadium.space.CelestialWorld.of(server.overworld());
				var solar = dev.vanadium.space.SolarWorld.of(server);
				if (solar != null) solar.send(handler.getPlayer());
				else if (system != null) sender.sendPacket(dev.vanadium.space.CelestialWorld.payload(system));
				sender.sendPacket(new PlanetWeatherPayload(server.overworld().getRainLevel(1), server.overworld().getThunderLevel(1)));
				for (var level : server.getAllLevels()) {
					var layout = SeamLayout.of(level);
					if (level.getChunkSource().getGenerator() instanceof CubeSettings.Holder holder && holder.vanadium$planet() != null)
						sender.sendPacket(new PlanetLayersPayload(layout.body.id(), layout.deepslateDepth, layout.coreDepth));
					if (layout != null && !layout.nether && layout.atmosphere && !dev.vanadium.space.SolarWorld.retired(level))
						sender.sendPacket(dev.vanadium.weather.WeatherWorld.payload(level));
				}
				// The map is made in the background and goes out when it is ready.
				PlanetMap.of(server.overworld()).thenAccept(data -> server.execute(() -> {
					if (handler.getPlayer().connection == handler) {
						ServerPlayNetworking.send(handler.getPlayer(), new PlanetPayload(data));
					}
				})).exceptionally(error -> {
					org.slf4j.LoggerFactory.getLogger("vanadium").error("The planet map failed", error);
					return null;
				});
			}
		});
	}
}
