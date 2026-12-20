package dev.vanadium.client;

import dev.vanadium.client.render.CubeSky;
import dev.vanadium.client.render.SeamRenderer;
import dev.vanadium.cube.CubePlanetMath;
import dev.vanadium.cube.SeamLayout;
import dev.vanadium.network.CubeNetworking;
import dev.vanadium.terrain.TerrainView;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.multiplayer.ClientLevel;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.piston.MovingPistonBlock;
import net.minecraft.world.level.block.piston.PistonMovingBlockEntity;

public class VanadiumClient implements ClientModInitializer {
	@Override
	public void onInitializeClient() {
		dev.vanadium.migration.ConfigMigration.prepare(FabricLoader.getInstance().getConfigDir());
		net.fabricmc.fabric.api.client.networking.v1.ClientLoginNetworking.registerGlobalReceiver(
			dev.vanadium.network.VersionHandshake.CHANNEL, (client, handler, request, listener) ->
				java.util.concurrent.CompletableFuture.completedFuture(dev.vanadium.network.VersionHandshake.version()));
		CubeSky.init();
		dev.vanadium.client.render.WeatherView.init();

		ClientPlayNetworking.registerGlobalReceiver(TerrainView.Update.TYPE, (update, context) -> {
			var player = context.player();
			((TerrainView.Connection) player.connection).vanadium$terrainView().receive(player.level(), update);
		});
		ClientPlayNetworking.registerGlobalReceiver(TerrainView.Column.TYPE, (column, context) -> {
			var player = context.player();
			((TerrainView.Connection) player.connection).vanadium$terrainView().receive(player.level(), column);
		});
		ClientPlayNetworking.registerGlobalReceiver(TerrainView.Handoff.TYPE, (handoff, context) ->
			((TerrainView.Connection) context.player().connection).vanadium$terrainView().prepare(handoff));
		ClientPlayNetworking.registerGlobalReceiver(dev.vanadium.terrain.TerrainObserver.TYPE, (frame, context) -> {
			var player = context.player();
			((TerrainView.Connection) player.connection).vanadium$terrainView().receive(player.level(), frame);
		});
		ClientPlayNetworking.registerGlobalReceiver(CubeNetworking.SeamPayload.TYPE, (payload, context) -> {
			CubePlanetMath.setEdgeRounding(payload.edgeRounding());
			SeamLayout overworld = new SeamLayout(payload.diameterChunks(), payload.deepslateDepth(), payload.coreDepth());
			SeamLayout.setClient(overworld, payload.cubeNether() ? SeamLayout.nether(overworld) : null);
			ClientLevel level = context.client().level;
			SeamClient.layout = level == null ? null : SeamLayout.of(level);
		});

		ClientPlayNetworking.registerGlobalReceiver(CubeNetworking.PlanetPayload.TYPE, (payload, context) -> context.client().execute(() -> dev.vanadium.client.render.PlanetView.load(payload.data())));
		ClientPlayNetworking.registerGlobalReceiver(CubeNetworking.SurfaceTilePayload.TYPE, (payload, context) ->
			dev.vanadium.client.render.PlanetView.tile(payload.body(), payload.key(), payload.data()));
		ClientPlayNetworking.registerGlobalReceiver(CubeNetworking.SurfaceInvalidPayload.TYPE, (payload, context) ->
			dev.vanadium.client.render.PlanetView.invalidate(payload.body(), payload.keys()));
		ClientPlayNetworking.registerGlobalReceiver(CubeNetworking.CelestialPayload.TYPE, (payload, context) -> {
			dev.vanadium.space.CelestialWorld.setClient(new dev.vanadium.space.CelestialSystem(payload.radius(), payload.rounding(),
				payload.seed(), payload.yearDays(), payload.phaseDays(), payload.moon(), payload.rotationPeriodScale()));
			SeamClient.layout = context.client().level == null ? null : SeamLayout.of(context.client().level);
		});
		ClientPlayNetworking.registerGlobalReceiver(CubeNetworking.SolarPayload.TYPE, (payload, context) -> {
			dev.vanadium.space.CelestialWorld.receiveSimulation(payload.state(), payload.clock());
			SeamClient.layout = context.client().level == null ? null : SeamLayout.of(context.client().level);
		});
		ClientPlayNetworking.registerGlobalReceiver(CubeNetworking.PlanetLayersPayload.TYPE, (payload, context) -> {
			dev.vanadium.space.CelestialWorld.receiveLayers(payload);
			SeamClient.layout = context.client().level == null ? null : SeamLayout.of(context.client().level);
		});
		ClientTickEvents.START_CLIENT_TICK.register(client -> {
			if (client.level != null) dev.vanadium.space.CelestialWorld.clientTick(client.level);
		});
		ClientPlayNetworking.registerGlobalReceiver(CubeNetworking.BodyTransferPayload.TYPE, (payload, context) ->
			CubeFlight.prepareBodyTransfer(payload));
		ClientPlayNetworking.registerGlobalReceiver(CubeNetworking.PlanetWeatherPayload.TYPE, (payload, context) ->
			dev.vanadium.client.render.CelestialView.setPlanetWeather(payload.rain(), payload.thunder()));
		ClientPlayNetworking.registerGlobalReceiver(CubeNetworking.RegionalWeatherPayload.TYPE, (payload, context) ->
			dev.vanadium.client.render.WeatherView.receive(payload));
		net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> dev.vanadium.client.render.PlanetView.clear());

		// The seam chunks of the old level are of another cube, or of none.
		ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register((client, level) -> {
			SeamRenderer.clear();
			SeamClient.layout = SeamLayout.of(level);
		});

		ClientPlayNetworking.registerGlobalReceiver(CubeNetworking.MovingBlockPayload.TYPE, (payload, context) -> {
			ClientLevel level = context.client().level;
			if (level == null) {
				return;
			}
			BlockPos pos = payload.pos();
			// A move that the client ran itself already has its moving block. A new one would restart the animation.
			if (level.getBlockEntity(pos) instanceof PistonMovingBlockEntity own && own.getMovedState() == payload.movedState()
				&& own.getDirection() == payload.direction() && own.isExtending() == payload.extending()) {
				return;
			}
			// The payload comes before the block update of the same tick.
			level.setBlock(pos, payload.pistonState(), Block.UPDATE_CLIENTS);
			level.setBlockEntity(MovingPistonBlock.newMovingBlockEntity(
				pos, payload.pistonState(), payload.movedState(), payload.direction(), payload.extending(), payload.source()
			));
		});

		ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
			CubeFlight.reset();
			SeamClient.layout = null;
			SeamLayout.setClient(null, null);
			dev.vanadium.space.CelestialWorld.setClient(null);
			dev.vanadium.client.render.CelestialView.clear();
			dev.vanadium.client.render.WeatherView.clear();
			SeamRenderer.clear();
		});
		// A vanilla world once opened with the cube of the world before it, so DISCONNECT alone is not enough. INIT
		// comes before the server can send the layout of a cube world.
		ClientPlayConnectionEvents.INIT.register((handler, client) -> {
			SeamClient.layout = null;
			SeamLayout.setClient(null, null);
			dev.vanadium.space.CelestialWorld.setClient(null);
			dev.vanadium.client.render.CelestialView.clear();
			dev.vanadium.client.render.WeatherView.clear();
			SeamRenderer.clear();
			dev.vanadium.client.render.PlanetView.clear();
		});
	}
}
